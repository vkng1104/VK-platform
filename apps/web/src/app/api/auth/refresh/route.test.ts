import { NextRequest } from "next/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  authSettings: vi.fn(),
  clearSession: vi.fn(),
  readSession: vi.fn(),
  refreshSession: vi.fn(),
  writeSession: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/navigation", () => ({
  redirect: (path: string) => {
    throw new Error(`redirect to ${path}`);
  },
}));
vi.mock("@/features/auth/refresh.server", async (importOriginal) => ({
  ...(await importOriginal<
    typeof import("@/features/auth/refresh.server")
  >()),
  refreshSession: mocks.refreshSession,
}));
vi.mock("@/features/auth/session.server", () => ({
  clearSession: mocks.clearSession,
  readSession: mocks.readSession,
  writeSession: mocks.writeSession,
}));
vi.mock("@/features/auth/settings.server", () => ({
  authSettings: mocks.authSettings,
}));

import { IamApiError } from "@/lib/iam-api.server";

import { GET } from "./route";

const now = Date.parse("2026-12-26T01:00:00Z");
const settings = { sessionKey: Buffer.alloc(32, 7) };
const renewed = { accessToken: "new-access-token" };

function sessionFrom(secondsAgo: number) {
  const obtainedAt = now - secondsAgo * 1_000;
  return {
    accessToken: "access-token",
    accessTokenExpiresAt: obtainedAt + 300_000,
    obtainedAt,
  };
}

const expired = sessionFrom(600);
const older = sessionFrom(120);
const fresh = sessionFrom(59);

function open(query: string, mode = "navigate"): Promise<Response> {
  return GET(
    new NextRequest(`https://web.test/api/auth/refresh?${query}`, {
      headers: { "sec-fetch-mode": mode },
    }),
  );
}

function rejectedQuery(session: { obtainedAt: number }): string {
  return `return_to=/account&rejected=${session.obtainedAt}`;
}

describe("refresh handler", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.useFakeTimers({ now });
    vi.spyOn(console, "warn").mockImplementation(() => {});
    mocks.authSettings.mockReturnValue(settings);
    mocks.refreshSession.mockResolvedValue(renewed);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("renews an expired session and goes back to the page", async () => {
    mocks.readSession.mockResolvedValue(expired);

    await expect(open("return_to=/account")).rejects.toThrow(
      /^redirect to \/account$/,
    );
    expect(mocks.refreshSession).toHaveBeenCalledWith(expired, settings);
    expect(mocks.writeSession).toHaveBeenCalledWith(
      renewed,
      settings.sessionKey,
    );
  });

  it.each(["", "return_to=https://evil.test", "return_to=//evil.test"])(
    "refuses to go back to an unknown page: %j",
    async (query) => {
      const response = await open(query);

      expect(response.status).toBe(400);
      expect(mocks.readSession).not.toHaveBeenCalled();
    },
  );

  it("leaves the refresh to a page load when Next's router asks", async () => {
    mocks.readSession.mockResolvedValue(expired);

    const response = await open("return_to=/account", "cors");

    expect(response.status).toBe(204);
    expect(mocks.refreshSession).not.toHaveBeenCalled();
  });

  it("asks a visitor without a session to sign in", async () => {
    await expect(open("return_to=/account")).rejects.toThrow(
      "redirect to /sign-in",
    );
  });

  it.each([
    ["the token is still valid", "return_to=/account"],
    ["the API refused an earlier token", rejectedQuery(expired)],
  ])("keeps the tokens when %s", async (_name, query) => {
    mocks.readSession.mockResolvedValue(older);

    await expect(open(query)).rejects.toThrow(/^redirect to \/account$/);
    expect(mocks.refreshSession).not.toHaveBeenCalled();
  });

  it("renews a valid token that the API refused", async () => {
    mocks.readSession.mockResolvedValue(older);

    await expect(open(rejectedQuery(older))).rejects.toThrow(
      /^redirect to \/account$/,
    );
    expect(mocks.refreshSession).toHaveBeenCalledOnce();
  });

  it("signs out when the API refuses even a new token", async () => {
    mocks.readSession.mockResolvedValue(fresh);

    await expect(open(rejectedQuery(fresh))).rejects.toThrow(
      "redirect to /sign-in",
    );
    expect(mocks.clearSession).toHaveBeenCalledOnce();
    expect(mocks.refreshSession).not.toHaveBeenCalled();
  });

  it("signs out when IAM has ended the session", async () => {
    mocks.readSession.mockResolvedValue(expired);
    mocks.refreshSession.mockRejectedValue(
      new IamApiError({
        status: 400,
        code: "invalid_grant",
        message: "",
        retryable: false,
      }),
    );

    await expect(open("return_to=/account")).rejects.toThrow(
      "redirect to /sign-in",
    );
    expect(mocks.clearSession).toHaveBeenCalledOnce();
  });

  it.each([
    ["does not answer", new DOMException("timed out", "TimeoutError")],
    [
      "refuses our client",
      new IamApiError({
        status: 401,
        code: "invalid_client",
        message: "",
        retryable: false,
      }),
    ],
  ])("keeps the session when IAM %s", async (_name, error) => {
    mocks.readSession.mockResolvedValue(expired);
    mocks.refreshSession.mockRejectedValue(error);

    await expect(open("return_to=/account")).rejects.toThrow(
      `redirect to /account?refresh_failed_at=${now}`,
    );
    expect(mocks.clearSession).not.toHaveBeenCalled();
    expect(console.warn).toHaveBeenCalledOnce();
  });
});
