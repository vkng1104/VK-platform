import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  authSettings: vi.fn(),
  readSession: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/navigation", () => ({
  redirect: (path: string) => {
    throw new Error(`redirect to ${path}`);
  },
}));
vi.mock("@/features/auth/actions", () => ({ signIn: vi.fn() }));
vi.mock("@/features/auth/session.server", () => ({
  readSession: mocks.readSession,
}));
vi.mock("@/features/auth/settings.server", () => ({
  authSettings: mocks.authSettings,
}));

import SignInPage from "./page";

describe("sign-in page", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    mocks.authSettings.mockReturnValue({});
  });

  it("asks for an email address", async () => {
    const markup = renderToStaticMarkup(await SignInPage());

    expect(markup).toContain('type="email"');
    expect(markup).toContain("Send code");
    expect(markup).not.toContain("Cancel");
  });

  it("says so when sign-in is off", async () => {
    mocks.authSettings.mockReturnValue(undefined);

    const markup = renderToStaticMarkup(await SignInPage());

    expect(markup).toContain("Sign-in is not available right now.");
    expect(markup).not.toContain("<form");
  });

  it("opens the account of a visitor who is already signed in", async () => {
    mocks.readSession.mockResolvedValue({});

    await expect(SignInPage()).rejects.toThrow("redirect to /account");
  });
});
