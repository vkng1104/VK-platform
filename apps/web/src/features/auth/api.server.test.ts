import { createHash } from "node:crypto";

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const visitorHeaders = vi.hoisted(() => ({
  authorization: "Basic credentials",
  "x-visitor-address": "203.0.113.7",
}));

vi.mock("server-only", () => ({}));
vi.mock("@/lib/visitor-address.server", () => ({
  visitorHeaders: async () => visitorHeaders,
}));

import {
  createSession,
  endSession,
  refreshTokens,
  startSignIn,
  verifySignInCode,
} from "./api.server";
import type { AuthSettings } from "./settings.server";

const baseUrl = "https://iam.example.test";
const now = Date.parse("2026-12-26T01:00:00Z");
const challengeId = "123e4567-e89b-42d3-a456-426614174000";
const settings: AuthSettings = {
  audience: "vk-platform-web",
  clientId: "vk-platform-bff",
  // Encoding "+" and "/" shows which endpoint expects an encoded secret.
  clientSecret: "secret+/with-symbols",
  redirectUri: "https://web.example.test/api/auth/callback",
  sessionKey: Buffer.alloc(32, 7),
};
const tokenResponse = {
  access_token: "new-access-token",
  refresh_token: "new-refresh-token",
  expires_in: 300,
  token_type: "Bearer",
};
const tokens = {
  accessToken: "new-access-token",
  accessTokenExpiresAt: now + 300_000,
  refreshToken: "new-refresh-token",
  obtainedAt: now,
};

function basic(credentials: string): string {
  return `Basic ${Buffer.from(credentials).toString("base64")}`;
}

/** Answers like IAM, and keeps each request for the test to check. */
function fakeIam({
  location = (state: string) =>
    `${settings.redirectUri}?code=authorization-code&state=${state}`,
  token = tokenResponse as Record<string, unknown>,
} = {}) {
  const requests = new Map<string, Request>();
  const fetcher = vi.fn<typeof fetch>(async (input, init) => {
    const request = new Request(input, init);
    const url = new URL(request.url);
    requests.set(url.pathname, request.clone());

    switch (url.pathname) {
      case "/api/v1/authentication/grants/exchange":
        return Response.json(
          { session: { expires_at: "2027-01-25T01:00:00Z" } },
          {
            headers: {
              "set-cookie":
                "VK_IAM_SESSION=browser-session; Path=/; HttpOnly; SameSite=Lax",
            },
          },
        );
      case "/oauth2/authorize":
        return new Response(null, {
          status: 302,
          headers: {
            location: location(url.searchParams.get("state") ?? ""),
          },
        });
      default:
        return Response.json(token);
    }
  });

  return { options: { baseUrl, fetcher }, requests };
}

describe("IAM sign-in requests", () => {
  beforeEach(() => {
    vi.useFakeTimers({ now, toFake: ["Date"] });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("asks IAM to email a code", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json({
        challenge: {
          id: challengeId,
          masked_email: "r******r@example.com",
          expires_at: "2026-12-26T01:05:00Z",
          resend_after: "2026-12-26T01:01:00Z",
        },
      }),
    );

    await expect(
      startSignIn("reviewer@example.com", { baseUrl, fetcher }),
    ).resolves.toMatchObject({
      id: challengeId,
      maskedEmail: "r******r@example.com",
    });

    const [url, init] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(`${baseUrl}/api/v1/authentication/challenges`);
    expect(init?.body).toBe('{"email":"reviewer@example.com"}');
    expect(init?.headers).toMatchObject(visitorHeaders);
  });

  it("exchanges the code for a grant", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json({ grant: { value: "grant-value" } }),
    );

    await expect(
      verifySignInCode(challengeId, "123456", { baseUrl, fetcher }),
    ).resolves.toBe("grant-value");

    const [url, init] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(
      `${baseUrl}/api/v1/authentication/challenges/${challengeId}/verify`,
    );
    expect(init?.body).toBe('{"code":"123456"}');
  });

  it("turns a grant into a session through the OAuth code flow", async () => {
    const { options, requests } = fakeIam();

    await expect(
      createSession("grant-value", settings, options),
    ).resolves.toEqual({
      ...tokens,
      expiresAt: Date.parse("2027-01-25T01:00:00Z"),
    });

    const exchange = requests.get("/api/v1/authentication/grants/exchange")!;
    expect(exchange.headers.get("authorization")).toBe(
      basic("vk-platform-bff:secret+/with-symbols"),
    );
    expect(await exchange.json()).toEqual({
      grant: "grant-value",
      audience: "vk-platform-web",
    });

    const authorize = requests.get("/oauth2/authorize")!;
    const query = Object.fromEntries(new URL(authorize.url).searchParams);
    expect(authorize.headers.get("cookie")).toBe(
      "VK_IAM_SESSION=browser-session",
    );
    expect(query).toEqual({
      response_type: "code",
      client_id: "vk-platform-bff",
      redirect_uri: settings.redirectUri,
      scope: "api.access",
      state: expect.stringMatching(/^[\w-]{22}$/),
      code_challenge: expect.any(String),
      code_challenge_method: "S256",
    });

    const token = requests.get("/oauth2/token")!;
    const form = Object.fromEntries(new URLSearchParams(await token.text()));
    expect(token.headers.get("authorization")).toBe(
      basic("vk-platform-bff:secret%2B%2Fwith-symbols"),
    );
    expect(form).toEqual({
      grant_type: "authorization_code",
      code: "authorization-code",
      code_verifier: expect.stringMatching(/^[\w-]{43}$/),
      redirect_uri: settings.redirectUri,
    });
    expect(query.code_challenge).toBe(
      createHash("sha256").update(form.code_verifier).digest("base64url"),
    );
  });

  it.each([
    [
      "another site",
      (state: string) => `https://evil.example.test/?code=abc&state=${state}`,
    ],
    [
      "a longer path than the registered one",
      (state: string) => `${settings.redirectUri}.evil?code=abc&state=${state}`,
    ],
    ["another state", () => `${settings.redirectUri}?code=abc&state=other`],
    [
      "an error",
      (state: string) =>
        `${settings.redirectUri}?error=access_denied&state=${state}`,
    ],
  ])("stops when IAM redirects with %s", async (_name, location) => {
    const { options, requests } = fakeIam({ location });

    await expect(
      createSession("grant-value", settings, options),
    ).rejects.toThrow("IAM did not answer the authorization request");
    expect(requests.has("/oauth2/token")).toBe(false);
  });

  it("gets new tokens for a refresh token", async () => {
    const { options, requests } = fakeIam();

    await expect(
      refreshTokens("old-refresh-token", settings, options),
    ).resolves.toEqual(tokens);

    expect(await requests.get("/oauth2/token")!.text()).toBe(
      "grant_type=refresh_token&refresh_token=old-refresh-token",
    );
  });

  it.each(["access_token", "refresh_token", "expires_in"])(
    "rejects a token response without %s",
    async (field) => {
      const { options } = fakeIam({
        token: { ...tokenResponse, [field]: undefined },
      });

      await expect(
        refreshTokens("old-refresh-token", settings, options),
      ).rejects.toThrow("IAM returned an invalid response");
    },
  );

  it("ends the session with its access token", async () => {
    const fetcher = vi.fn<typeof fetch>(
      async () => new Response(null, { status: 204 }),
    );

    await endSession("access-token", { baseUrl, fetcher });

    const [url, init] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(`${baseUrl}/api/v1/authentication/logout`);
    expect(init).toMatchObject({
      method: "POST",
      headers: { authorization: "Bearer access-token" },
    });
  });
});
