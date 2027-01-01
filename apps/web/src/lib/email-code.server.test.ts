import { describe, expect, it, vi } from "vitest";

vi.mock("server-only", () => ({}));

import {
  readEmailChallenge,
  readEmailCodeForm,
  withError,
  withIamError,
  type EmailCodeState,
} from "./email-code.server";
import { IamApiError } from "./iam-api.server";

const challengeId = "123e4567-e89b-42d3-a456-426614174000";
const codeState: EmailCodeState = {
  phase: "code",
  challengeId,
  maskedEmail: "r******r@example.com",
  expiresAt: "2026-10-07T01:05:00Z",
  resendAfter: "2026-10-07T01:01:00Z",
};

function form(values: Record<string, string>): FormData {
  const formData = new FormData();
  for (const [name, value] of Object.entries(values)) {
    formData.set(name, value);
  }
  return formData;
}

function iamError(code: string, retryAfterSeconds?: number): IamApiError {
  return new IamApiError({
    status: 400,
    code,
    message: "upstream wording",
    retryable: false,
    retryAfterSeconds,
  });
}

describe("email and code form", () => {
  it.each(["start", "resend"])("reads a normalized address to %s", (intent) => {
    expect(
      readEmailCodeForm(form({ intent, email: "  Reviewer@Example.COM " })),
    ).toEqual({ intent: "start", email: "reviewer@example.com" });
  });

  it.each([
    ["", "Enter an email address."],
    ["not-an-email", "Enter a valid email address."],
    [`name@${"a".repeat(250)}.com`, "Enter a valid email address."],
  ])("rejects the address %j", (email, error) => {
    expect(readEmailCodeForm(form({ intent: "start", email }))).toEqual({
      intent: "invalid",
      error,
    });
  });

  it("reads the code of a challenge", () => {
    expect(
      readEmailCodeForm(
        form({ intent: "verify", challenge_id: challengeId, code: " 123456 " }),
      ),
    ).toEqual({ intent: "verify", challengeId, code: "123456" });
  });

  it.each(["", "123", "12ab56", "1234567"])(
    "rejects the code %j",
    (code) => {
      expect(
        readEmailCodeForm(
          form({ intent: "verify", challenge_id: challengeId, code }),
        ),
      ).toEqual({
        intent: "invalid",
        error: "Enter the six-digit verification code.",
      });
    },
  );

  it("rejects a challenge ID that is not a UUID", () => {
    expect(
      readEmailCodeForm(
        form({ intent: "verify", challenge_id: "../sessions", code: "123456" }),
      ).intent,
    ).toBe("invalid");
  });

  it("ignores the fields that React adds", () => {
    expect(
      readEmailCodeForm(form({ $ACTION_ID: "internal", intent: "restart" })),
    ).toEqual({ intent: "restart" });
  });

  it.each([
    { intent: "restart", role: "admin" },
    { intent: "start", email: "reviewer@example.com", role: "admin" },
    {
      intent: "verify",
      challenge_id: challengeId,
      code: "123456",
      role: "admin",
    },
    { intent: "delete" },
    {},
  ])("rejects unexpected fields and intents: %j", (values) => {
    expect(
      readEmailCodeForm(form(values as Record<string, string>)).intent,
    ).toBe("invalid");
  });
});

describe("email challenge response", () => {
  it.each([
    undefined,
    { id: "private-canary" },
    {
      id: challengeId,
      masked_email: "r******r@example.com",
      expires_at: "soon",
      resend_after: "2026-10-07T01:01:00Z",
    },
  ])("rejects a malformed payload without echoing it", (payload) => {
    expect(() => readEmailChallenge(payload)).toThrow(
      "IAM returned an invalid response",
    );
  });
});

describe("email and code errors", () => {
  it.each([
    ["INVALID_EMAIL", "Enter a valid email address."],
    [
      "EMAIL_VERIFICATION_RATE_LIMITED",
      "Please wait before requesting another verification code.",
    ],
    ["INVALID_CODE_FORMAT", "Enter the six-digit verification code."],
    [
      "INVALID_VERIFICATION_ID",
      "The verification code is invalid or expired. Request a new code and try again.",
    ],
    [
      "INVALID_OR_EXPIRED_CODE",
      "The verification code is invalid or expired. Request a new code and try again.",
    ],
    ["EMAIL_DELIVERY_UNAVAILABLE", "Not available."],
  ])("maps %s and stays on the step", (code, error) => {
    expect(withIamError(codeState, iamError(code), "Not available.")).toEqual({
      ...codeState,
      error,
    });
  });

  it("treats a failure without an IAM answer as unavailable", () => {
    expect(
      withIamError(
        { phase: "email" },
        new Error("fetch failed"),
        "Not available.",
      ),
    ).toEqual({ phase: "email", error: "Not available." });
  });

  it("holds back the next code for as long as IAM asks", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-10-07T01:10:00Z"));

    try {
      expect(
        withIamError(
          codeState,
          iamError("EMAIL_VERIFICATION_RATE_LIMITED", 42),
          "Not available.",
        ),
      ).toEqual({
        ...codeState,
        error:
          "Please wait 42 seconds before requesting another verification code.",
        resendAfter: "2026-10-07T01:10:42.000Z",
        retryAfterSeconds: 42,
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it("replaces an earlier error", () => {
    expect(withError({ phase: "email", error: "First." }, "Second.")).toEqual({
      phase: "email",
      error: "Second.",
    });
  });
});
