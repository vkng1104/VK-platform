import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("server-only", () => ({}));

import { authSettings } from "./settings.server";

const sessionKey = Buffer.alloc(32, 7);

describe("sign-in settings", () => {
  beforeEach(() => {
    vi.unstubAllEnvs();
    vi.stubEnv("IAM_AUTHENTICATION_AUDIENCE", "vk-platform-web");
    vi.stubEnv("IAM_BFF_CLIENT_ID", "vk-platform-bff");
    vi.stubEnv("IAM_BFF_CLIENT_SECRET", "client-secret");
    vi.stubEnv("IAM_OAUTH_BFF_REDIRECT_URI", "https://web.test/callback");
    vi.stubEnv("WEB_SESSION_KEY", sessionKey.toString("base64"));
  });

  it("reads every setting", () => {
    expect(authSettings()).toEqual({
      audience: "vk-platform-web",
      clientId: "vk-platform-bff",
      clientSecret: "client-secret",
      redirectUri: "https://web.test/callback",
      sessionKey,
    });
  });

  it.each([
    "IAM_AUTHENTICATION_AUDIENCE",
    "IAM_BFF_CLIENT_ID",
    "IAM_BFF_CLIENT_SECRET",
    "IAM_OAUTH_BFF_REDIRECT_URI",
    "WEB_SESSION_KEY",
  ])("turns sign-in off without %s", (name) => {
    vi.stubEnv(name, "");

    expect(authSettings()).toBeUndefined();
  });

  it("turns sign-in off when the session key is not 32 bytes", () => {
    vi.stubEnv("WEB_SESSION_KEY", Buffer.alloc(16, 7).toString("base64"));

    expect(authSettings()).toBeUndefined();
  });
});
