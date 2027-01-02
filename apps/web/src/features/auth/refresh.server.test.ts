import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ refreshTokens: vi.fn() }));

vi.mock("server-only", () => ({}));
vi.mock("./api.server", () => ({ refreshTokens: mocks.refreshTokens }));

import { needsRefresh, refreshPath, refreshSession } from "./refresh.server";
import type { Session } from "./session.server";
import type { AuthSettings } from "./settings.server";

const now = Date.parse("2026-12-26T01:00:00Z");
const settings = {} as AuthSettings;
const tokens = {
  accessToken: "new-access-token",
  accessTokenExpiresAt: now + 300_000,
  refreshToken: "new-refresh-token",
  obtainedAt: now,
};

// Each test needs its own refresh token, because results are remembered by it.
let count = 0;
function newSession(): Session {
  count += 1;
  return {
    accessToken: "old-access-token",
    accessTokenExpiresAt: now,
    refreshToken: `old-refresh-token-${count}`,
    obtainedAt: now - 300_000,
    expiresAt: now + 86_400_000,
  };
}

describe("session refresh", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.useFakeTimers({ now });
    mocks.refreshTokens.mockResolvedValue(tokens);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("is needed from 30 seconds before the access token expires", () => {
    const session = { ...newSession(), accessTokenExpiresAt: now + 30_000 };

    expect(needsRefresh(session, now)).toBe(false);
    expect(needsRefresh(session, now + 1)).toBe(true);
  });

  it("links to the refresh handler", () => {
    expect(refreshPath("/account")).toBe(
      "/api/auth/refresh?return_to=%2Faccount",
    );
    expect(refreshPath("/account", 123)).toBe(
      "/api/auth/refresh?return_to=%2Faccount&rejected=123",
    );
  });

  it("gets new tokens without extending the session", async () => {
    const session = newSession();

    await expect(refreshSession(session, settings)).resolves.toEqual({
      ...tokens,
      expiresAt: session.expiresAt,
    });
  });

  it("uses a refresh token once for requests within a minute", async () => {
    const session = newSession();

    const [first, second] = await Promise.all([
      refreshSession(session, settings),
      refreshSession({ ...session }, settings),
    ]);
    vi.advanceTimersByTime(59_999);
    const late = await refreshSession(session, settings);

    expect(mocks.refreshTokens).toHaveBeenCalledOnce();
    expect(second).toEqual(first);
    expect(late).toEqual(first);
  });

  it("forgets the new tokens after a minute", async () => {
    const session = newSession();

    await refreshSession(session, settings);
    vi.advanceTimersByTime(60_000);
    await refreshSession(session, settings);

    expect(mocks.refreshTokens).toHaveBeenCalledTimes(2);
  });

  it("shares a failure only with requests that were already waiting", async () => {
    const session = newSession();
    mocks.refreshTokens.mockRejectedValueOnce(new Error("timed out"));

    const results = await Promise.allSettled([
      refreshSession(session, settings),
      refreshSession(session, settings),
    ]);

    expect(results.map(({ status }) => status)).toEqual([
      "rejected",
      "rejected",
    ]);
    expect(mocks.refreshTokens).toHaveBeenCalledOnce();
    await expect(refreshSession(session, settings)).resolves.toMatchObject(
      tokens,
    );
  });
});
