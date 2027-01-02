import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  getCurrentAccount: vi.fn(),
  readSession: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/navigation", () => ({
  redirect: (path: string) => {
    throw new Error(`redirect to ${path}`);
  },
}));
vi.mock("@/features/account/api", () => ({
  getCurrentAccount: mocks.getCurrentAccount,
}));
vi.mock("@/features/auth/actions", () => ({ signOut: vi.fn() }));
vi.mock("@/features/auth/session.server", () => ({
  readSession: mocks.readSession,
}));

import { ApiError } from "@/lib/api";

import AccountPage from "./page";

const session = {
  accessToken: "access-token-canary",
  accessTokenExpiresAt: Date.now() + 300_000,
  refreshToken: "refresh-token-canary",
  obtainedAt: 123,
};
const expired = { ...session, accessTokenExpiresAt: 0 };
const unauthorized = new ApiError(401, "INVALID_ACCESS_TOKEN", "");

async function open(refreshFailedAt?: number): Promise<string> {
  const query = refreshFailedAt
    ? { refresh_failed_at: String(refreshFailedAt) }
    : {};
  return renderToStaticMarkup(
    await AccountPage({ searchParams: Promise.resolve(query) }),
  );
}

describe("account page", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    mocks.readSession.mockResolvedValue(session);
    mocks.getCurrentAccount.mockResolvedValue({ id: "account-id" });
  });

  it("shows the account without its tokens", async () => {
    const markup = await open();

    expect(mocks.getCurrentAccount).toHaveBeenCalledWith("access-token-canary");
    expect(markup).toContain("account-id");
    expect(markup).toContain("Sign out");
    expect(markup).not.toContain("canary");
  });

  it("asks a visitor without a session to sign in", async () => {
    mocks.readSession.mockResolvedValue(undefined);

    await expect(open()).rejects.toThrow("redirect to /sign-in");
  });

  it.each([
    ["before it calls the API with expired ones", undefined],
    ["again some time after that failed", Date.now() - 10_000],
  ])("gets new tokens %s", async (_name, refreshFailedAt) => {
    mocks.readSession.mockResolvedValue(expired);

    await expect(open(refreshFailedAt)).rejects.toThrow(
      /^redirect to \/api\/auth\/refresh\?return_to=%2Faccount$/,
    );
    expect(mocks.getCurrentAccount).not.toHaveBeenCalled();
  });

  it("gets new tokens when the API refuses this one", async () => {
    mocks.getCurrentAccount.mockRejectedValue(unauthorized);

    await expect(open()).rejects.toThrow(
      "redirect to /api/auth/refresh?return_to=%2Faccount&rejected=123",
    );
  });

  it.each([
    ["the API is down", session, new Error("fetch failed"), undefined],
    ["IAM could not renew the tokens", expired, unauthorized, Date.now()],
  ])("keeps the visitor signed in when %s", async (...testCase) => {
    const [, current, error, refreshFailedAt] = testCase;
    mocks.readSession.mockResolvedValue(current);
    mocks.getCurrentAccount.mockRejectedValue(error);

    const markup = await open(refreshFailedAt);

    expect(markup).toContain("You are still signed in");
    expect(markup).toContain("Try again");
    expect(markup).toContain("Sign out");
  });
});
