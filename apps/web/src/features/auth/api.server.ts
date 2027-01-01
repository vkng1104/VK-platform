import "server-only";

import { createHash, randomBytes } from "node:crypto";

import {
  readEmailChallenge,
  type EmailChallenge,
  type EmailChallengePayload,
} from "@/lib/email-code.server";
import {
  postIamJson,
  requestIam,
  requiredString,
  requiredTimestamp,
  type IamRequestOptions,
} from "@/lib/iam-api.server";

import type { Session } from "./session.server";
import type { AuthSettings } from "./settings.server";

interface StartChallengeEnvelope {
  challenge?: EmailChallengePayload;
}

interface GrantEnvelope {
  grant?: { value?: unknown };
}

interface IamSessionEnvelope {
  session?: { expires_at?: unknown };
}

interface TokenPayload {
  access_token?: unknown;
  expires_in?: unknown;
  refresh_token?: unknown;
}

type Tokens = Omit<Session, "expiresAt">;

export async function startSignIn(
  email: string,
  options?: IamRequestOptions,
): Promise<EmailChallenge> {
  const payload = await postIamJson<StartChallengeEnvelope>(
    "/api/v1/authentication/challenges",
    { email },
    options,
  );

  return readEmailChallenge(payload.challenge);
}

/** Checks an emailed code, which works once, and returns the grant that createSession needs. */
export async function verifySignInCode(
  challengeId: string,
  code: string,
  options?: IamRequestOptions,
): Promise<string> {
  const payload = await postIamJson<GrantEnvelope>(
    `/api/v1/authentication/challenges/${encodeURIComponent(challengeId)}/verify`,
    { code },
    options,
  );

  return requiredString(payload.grant?.value);
}

/** Turns a grant into a session by doing the browser's part of the OAuth code flow on this server. */
export async function createSession(
  grant: string,
  settings: AuthSettings,
  options?: IamRequestOptions,
): Promise<Session> {
  const { cookie, expiresAt } = await exchangeGrant(grant, settings, options);
  const verifier = randomBytes(32).toString("base64url");
  const code = await authorize(cookie, verifier, settings, options);
  const tokens = await requestTokens(
    {
      grant_type: "authorization_code",
      code,
      code_verifier: verifier,
      redirect_uri: settings.redirectUri,
    },
    settings,
    options,
  );

  return { ...tokens, expiresAt };
}

/** IAM ends the session if a refresh token is used twice. Call this only through refreshSession. */
export function refreshTokens(
  refreshToken: string,
  settings: AuthSettings,
  options?: IamRequestOptions,
): Promise<Tokens> {
  return requestTokens(
    { grant_type: "refresh_token", refresh_token: refreshToken },
    settings,
    options,
  );
}

export async function endSession(
  accessToken: string,
  options?: IamRequestOptions,
): Promise<void> {
  await requestIam(
    "/api/v1/authentication/logout",
    {
      method: "POST",
      headers: { authorization: `Bearer ${accessToken}` },
    },
    options,
  );
}

async function exchangeGrant(
  grant: string,
  { audience, clientId, clientSecret }: AuthSettings,
  options?: IamRequestOptions,
): Promise<{ cookie: string; expiresAt: number }> {
  const response = await requestIam(
    "/api/v1/authentication/grants/exchange",
    {
      method: "POST",
      headers: {
        accept: "application/json",
        authorization: basicAuthorization(clientId, clientSecret),
        "content-type": "application/json",
      },
      body: JSON.stringify({ grant, audience }),
    },
    options,
  );
  const payload = (await response.json()) as IamSessionEnvelope;

  return {
    cookie: response.headers
      .getSetCookie()
      .map((header) => header.split(";", 1)[0])
      .join("; "),
    expiresAt: Date.parse(requiredTimestamp(payload.session?.expires_at)),
  };
}

async function authorize(
  cookie: string,
  verifier: string,
  { clientId, redirectUri }: AuthSettings,
  options?: IamRequestOptions,
): Promise<string> {
  const state = randomBytes(16).toString("base64url");
  const parameters = new URLSearchParams({
    response_type: "code",
    client_id: clientId,
    redirect_uri: redirectUri,
    scope: "api.access",
    state,
    code_challenge: createHash("sha256").update(verifier).digest("base64url"),
    code_challenge_method: "S256",
  });
  const response = await requestIam(
    `/oauth2/authorize?${parameters}`,
    { headers: { cookie } },
    options,
  );

  const location = response.headers.get("location") ?? "";
  const answer = new URL(location, redirectUri);
  const code = answer.searchParams.get("code");
  if (
    !location.startsWith(`${redirectUri}?`) ||
    answer.searchParams.get("state") !== state ||
    !code
  ) {
    throw new Error("IAM did not answer the authorization request with a code");
  }

  return code;
}

async function requestTokens(
  form: Record<string, string>,
  { clientId, clientSecret }: AuthSettings,
  options?: IamRequestOptions,
): Promise<Tokens> {
  const obtainedAt = Date.now();
  const response = await requestIam(
    "/oauth2/token",
    {
      method: "POST",
      headers: {
        accept: "application/json",
        // OAuth form-encodes both values first. IAM's own endpoints do not.
        authorization: basicAuthorization(
          encodeURIComponent(clientId),
          encodeURIComponent(clientSecret),
        ),
      },
      body: new URLSearchParams(form),
    },
    options,
  );
  const payload = (await response.json()) as TokenPayload;
  if (typeof payload.expires_in !== "number") {
    throw new Error("IAM returned an invalid response");
  }

  return {
    accessToken: requiredString(payload.access_token),
    accessTokenExpiresAt: obtainedAt + payload.expires_in * 1_000,
    refreshToken: requiredString(payload.refresh_token),
    obtainedAt,
  };
}

function basicAuthorization(clientId: string, clientSecret: string): string {
  return `Basic ${Buffer.from(`${clientId}:${clientSecret}`).toString("base64")}`;
}
