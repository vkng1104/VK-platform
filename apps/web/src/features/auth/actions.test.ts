import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  authSettings: vi.fn(),
  clearSession: vi.fn(),
  createSession: vi.fn(),
  endSession: vi.fn(),
  needsRefresh: vi.fn(),
  readSession: vi.fn(),
  refreshSession: vi.fn(),
  startSignIn: vi.fn(),
  verifySignInCode: vi.fn(),
  writeSession: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/navigation", () => ({
  redirect: (path: string) => {
    throw new Error(`redirect to ${path}`);
  },
}));
vi.mock("./api.server", () => ({
  createSession: mocks.createSession,
  endSession: mocks.endSession,
  startSignIn: mocks.startSignIn,
  verifySignInCode: mocks.verifySignInCode,
}));
vi.mock("./refresh.server", () => ({
  needsRefresh: mocks.needsRefresh,
  refreshSession: mocks.refreshSession,
}));
vi.mock("./session.server", () => ({
  clearSession: mocks.clearSession,
  readSession: mocks.readSession,
  writeSession: mocks.writeSession,
}));
vi.mock("./settings.server", () => ({ authSettings: mocks.authSettings }));

import type { EmailCodeState } from "@/lib/email-code.server";
import { IamApiError } from "@/lib/iam-api.server";

import { signIn, signOut } from "./actions";

const challengeId = "123e4567-e89b-42d3-a456-426614174000";
const settings = { sessionKey: Buffer.alloc(32, 7) };
const session = { accessToken: "access-token" };
const challenge = {
  maskedEmail: "r******r@example.com",
  expiresAt: "2026-12-26T01:05:00Z",
  resendAfter: "2026-12-26T01:01:00Z",
};
const codeState: EmailCodeState = { phase: "code", challengeId, ...challenge };
const startOver = {
  phase: "email",
  error: "Sign-in could not be completed. Request a new code and try again.",
};

function form(values: Record<string, string>): FormData {
  const formData = new FormData();
  for (const [name, value] of Object.entries(values)) {
    formData.set(name, value);
  }
  return formData;
}

const emailForm = () =>
  form({ intent: "start", email: "reviewer@example.com" });
const codeForm = () =>
  form({ intent: "verify", challenge_id: challengeId, code: "123456" });

function iamError(status: number, code: string): IamApiError {
  return new IamApiError({ status, code, message: "", retryable: false });
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.spyOn(console, "warn").mockImplementation(() => {});
  mocks.authSettings.mockReturnValue(settings);
});

describe("sign in", () => {
  it("emails a code and asks for it", async () => {
    mocks.startSignIn.mockResolvedValue({ id: challengeId, ...challenge });

    await expect(signIn({ phase: "email" }, emailForm())).resolves.toEqual(
      codeState,
    );
    expect(mocks.startSignIn).toHaveBeenCalledWith("reviewer@example.com");
  });

  it("stores the session and opens the account page", async () => {
    mocks.verifySignInCode.mockResolvedValue("grant-value");
    mocks.createSession.mockResolvedValue(session);

    await expect(signIn(codeState, codeForm())).rejects.toThrow(
      "redirect to /account",
    );
    expect(mocks.verifySignInCode).toHaveBeenCalledWith(challengeId, "123456");
    expect(mocks.createSession).toHaveBeenCalledWith("grant-value", settings);
    expect(mocks.writeSession).toHaveBeenCalledWith(
      session,
      settings.sessionKey,
    );
  });

  it("goes back to the email step on request", async () => {
    await expect(
      signIn(codeState, form({ intent: "restart" })),
    ).resolves.toEqual({ phase: "email" });
  });

  it("does not call IAM with invalid input", async () => {
    await expect(
      signIn({ phase: "email" }, form({ intent: "start", email: "invalid" })),
    ).resolves.toEqual({
      phase: "email",
      error: "Enter a valid email address.",
    });
    expect(mocks.startSignIn).not.toHaveBeenCalled();
  });

  it("does not call IAM while sign-in is off", async () => {
    mocks.authSettings.mockReturnValue(undefined);

    await expect(signIn({ phase: "email" }, emailForm())).resolves.toEqual({
      phase: "email",
      error: "Sign-in is not available right now. Please try again later.",
    });
    expect(mocks.startSignIn).not.toHaveBeenCalled();
  });

  it("stays on the code step after a wrong code", async () => {
    mocks.verifySignInCode.mockRejectedValue(
      iamError(422, "INVALID_OR_EXPIRED_CODE"),
    );

    await expect(signIn(codeState, codeForm())).resolves.toMatchObject({
      ...codeState,
      error: expect.stringContaining("invalid or expired"),
    });
  });

  it("asks for a new code when IAM refuses the account of a correct one", async () => {
    mocks.verifySignInCode.mockRejectedValue(
      iamError(422, "AUTHENTICATION_FAILED"),
    );

    await expect(signIn(codeState, codeForm())).resolves.toEqual(startOver);
  });

  it("asks for a new code when IAM fails after accepting one", async () => {
    mocks.verifySignInCode.mockResolvedValue("grant-value");
    mocks.createSession.mockRejectedValue(iamError(503, "IAM_REQUEST_FAILED"));

    await expect(signIn(codeState, codeForm())).resolves.toEqual(startOver);
    expect(mocks.writeSession).not.toHaveBeenCalled();
    expect(console.warn).toHaveBeenCalledOnce();
  });
});

describe("sign out", () => {
  it("ends the session in IAM and in this browser", async () => {
    mocks.readSession.mockResolvedValue(session);

    await expect(signOut()).rejects.toThrow("redirect to /");
    expect(mocks.endSession).toHaveBeenCalledWith("access-token");
    expect(mocks.clearSession).toHaveBeenCalledOnce();
  });

  it("renews an expiring token first, because IAM needs a valid one", async () => {
    mocks.readSession.mockResolvedValue(session);
    mocks.needsRefresh.mockReturnValue(true);
    mocks.refreshSession.mockResolvedValue({ accessToken: "new-access-token" });

    await expect(signOut()).rejects.toThrow("redirect to /");
    expect(mocks.refreshSession).toHaveBeenCalledWith(session, settings);
    expect(mocks.endSession).toHaveBeenCalledWith("new-access-token");
  });

  it("still signs this browser out when IAM is down", async () => {
    mocks.readSession.mockResolvedValue(session);
    mocks.endSession.mockRejectedValue(new Error("fetch failed"));

    await expect(signOut()).rejects.toThrow("redirect to /");
    expect(mocks.clearSession).toHaveBeenCalledOnce();
    expect(console.warn).toHaveBeenCalledOnce();
  });

  it("does not call IAM without a session", async () => {
    await expect(signOut()).rejects.toThrow("redirect to /");
    expect(mocks.endSession).not.toHaveBeenCalled();
    expect(mocks.clearSession).toHaveBeenCalledOnce();
  });
});
