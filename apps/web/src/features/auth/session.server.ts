import "server-only";

import { createCipheriv, createDecipheriv, randomBytes } from "node:crypto";

import { cookies } from "next/headers";

import { authSettings } from "./settings.server";

/** What the browser's session cookie holds. All times are in milliseconds. */
export interface Session {
  accessToken: string;
  accessTokenExpiresAt: number;
  refreshToken: string;
  obtainedAt: number;
  expiresAt: number;
}

const algorithm = "aes-256-gcm";
const ivBytes = 12;
const tagBytes = 16;
// Part of the encryption, so a cookie in an older format no longer opens. Raise it with the format.
const format = Buffer.from("vk_session.v1");

export function encryptSession(session: Session, key: Buffer): string {
  const iv = randomBytes(ivBytes);
  const cipher = createCipheriv(algorithm, key, iv).setAAD(format);
  const content = Buffer.concat([
    cipher.update(JSON.stringify(session), "utf8"),
    cipher.final(),
  ]);

  return Buffer.concat([iv, cipher.getAuthTag(), content]).toString(
    "base64url",
  );
}

/** Undefined when the session has ended, or when the value was not written by us with this key. */
export function decryptSession(
  value: string,
  key: Buffer,
  now = Date.now(),
): Session | undefined {
  const bytes = Buffer.from(value, "base64url");

  try {
    const decipher = createDecipheriv(
      algorithm,
      key,
      bytes.subarray(0, ivBytes),
      { authTagLength: tagBytes },
    )
      .setAAD(format)
      .setAuthTag(bytes.subarray(ivBytes, ivBytes + tagBytes));
    const session = JSON.parse(
      Buffer.concat([
        decipher.update(bytes.subarray(ivBytes + tagBytes)),
        decipher.final(),
      ]).toString("utf8"),
    ) as Session;

    return session.expiresAt > now ? session : undefined;
  } catch {
    return undefined;
  }
}

function cookieAttributes() {
  const production = process.env.NODE_ENV === "production";

  return {
    // Browsers accept the `__Host-` prefix only over HTTPS, which local development lacks.
    name: production ? "__Host-vk_session" : "vk_session",
    httpOnly: true,
    path: "/",
    sameSite: "lax",
    secure: production,
  } as const;
}

export async function readSession(): Promise<Session | undefined> {
  const cookieStore = await cookies();
  const value = cookieStore.get(cookieAttributes().name)?.value;
  const settings = authSettings();

  return value && settings
    ? decryptSession(value, settings.sessionKey)
    : undefined;
}

export async function writeSession(
  session: Session,
  key: Buffer,
): Promise<void> {
  const cookieStore = await cookies();
  cookieStore.set({
    ...cookieAttributes(),
    value: encryptSession(session, key),
    expires: new Date(session.expiresAt),
  });
}

export async function clearSession(): Promise<void> {
  const cookieStore = await cookies();
  // A browser ignores a `__Host-` cookie without these attributes, even one that deletes it.
  cookieStore.set({ ...cookieAttributes(), value: "", maxAge: 0 });
}
