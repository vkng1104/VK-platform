import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  getCookie: vi.fn(),
  setCookie: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/headers", () => ({
  cookies: async () => ({ get: mocks.getCookie, set: mocks.setCookie }),
}));

import {
  clearSession,
  decryptSession,
  encryptSession,
  readSession,
  writeSession,
  type Session,
} from "./session.server";

const key = Buffer.alloc(32, 7);
const now = Date.parse("2026-12-26T01:00:00Z");
const session: Session = {
  accessToken: "access-token-canary",
  accessTokenExpiresAt: now + 300_000,
  refreshToken: "refresh-token-canary",
  obtainedAt: now,
  expiresAt: now + 30 * 24 * 60 * 60 * 1_000,
};

function flipByte(value: string, index: number): string {
  const bytes = Buffer.from(value, "base64url");
  bytes[index] ^= 1;
  return bytes.toString("base64url");
}

describe("session encryption", () => {
  it("returns the session it encrypted, without showing its tokens", () => {
    const value = encryptSession(session, key);

    expect(decryptSession(value, key, now)).toEqual(session);
    expect(Buffer.from(value, "base64url").toString("latin1")).not.toContain(
      "canary",
    );
    expect(encryptSession(session, key)).not.toBe(value);
  });

  it.each([
    ["the nonce", 0],
    ["the tag", 12],
    ["the content", 28],
  ])("rejects a changed byte in %s", (_name, index) => {
    const value = flipByte(encryptSession(session, key), index);

    expect(decryptSession(value, key, now)).toBeUndefined();
  });

  it.each(["", "not-a-session", "AAAA"])("rejects the value %j", (value) => {
    expect(decryptSession(value, key, now)).toBeUndefined();
  });

  it("rejects another key", () => {
    expect(
      decryptSession(encryptSession(session, key), Buffer.alloc(32, 8), now),
    ).toBeUndefined();
  });

  it("rejects a session that has ended", () => {
    const value = encryptSession(session, key);

    expect(decryptSession(value, key, session.expiresAt - 1)).toEqual(session);
    expect(decryptSession(value, key, session.expiresAt)).toBeUndefined();
  });
});

describe("session cookie", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.unstubAllEnvs();
    vi.stubEnv("IAM_AUTHENTICATION_AUDIENCE", "vk-platform-web");
    vi.stubEnv("IAM_BFF_CLIENT_ID", "vk-platform-bff");
    vi.stubEnv("IAM_BFF_CLIENT_SECRET", "client-secret");
    vi.stubEnv("IAM_OAUTH_BFF_REDIRECT_URI", "https://web.test/callback");
    vi.stubEnv("WEB_SESSION_KEY", key.toString("base64"));
  });

  it.each([
    ["production", "__Host-vk_session", true],
    ["development", "vk_session", false],
  ])("is safe to store in %s", async (environment, name, secure) => {
    vi.stubEnv("NODE_ENV", environment);
    const attributes = {
      name,
      httpOnly: true,
      path: "/",
      sameSite: "lax",
      secure,
    };

    await writeSession(session, key);
    await clearSession();

    expect(mocks.setCookie.mock.calls).toEqual([
      [
        {
          ...attributes,
          expires: new Date(session.expiresAt),
          value: expect.any(String),
        },
      ],
      [{ ...attributes, maxAge: 0, value: "" }],
    ]);
  });

  it("fits in a browser cookie with tokens of a realistic size", async () => {
    await writeSession(
      {
        ...session,
        accessToken: "a".repeat(1_200),
        refreshToken: "r".repeat(128),
      },
      key,
    );

    expect(mocks.setCookie.mock.calls[0][0].value.length).toBeLessThan(3_000);
  });

  it("reads the session back from the browser", async () => {
    const current = { ...session, expiresAt: Date.now() + 60_000 };
    mocks.getCookie.mockReturnValue({ value: encryptSession(current, key) });

    expect(await readSession()).toEqual(current);
    expect(mocks.getCookie).toHaveBeenCalledWith("vk_session");
  });

  it("finds no session without a cookie, or while sign-in is off", async () => {
    expect(await readSession()).toBeUndefined();

    mocks.getCookie.mockReturnValue({
      value: encryptSession(
        { ...session, expiresAt: Date.now() + 60_000 },
        key,
      ),
    });
    vi.stubEnv("WEB_SESSION_KEY", "");

    expect(await readSession()).toBeUndefined();
  });
});
