import "server-only";

import { hasOnlyExpectedFormFields } from "./form-fields";
import {
  IamApiError,
  requiredString,
  requiredTimestamp,
} from "./iam-api.server";

export interface EmailChallengePayload {
  id?: unknown;
  masked_email?: unknown;
  expires_at?: unknown;
  resend_after?: unknown;
}

/** What IAM returns after it sends a code. */
export interface EmailChallenge {
  id: string;
  maskedEmail: string;
  expiresAt: string;
  resendAfter: string;
}

interface EmailStep {
  phase: "email";
  error?: string;
  retryAfterSeconds?: number;
}

interface CodeStep {
  phase: "code";
  challengeId: string;
  maskedEmail: string;
  expiresAt: string;
  resendAfter: string;
  error?: string;
  retryAfterSeconds?: number;
}

/** The two steps every emailed code goes through: enter an email address, then the code. */
export type EmailCodeState = EmailStep | CodeStep;

type EmailCodeRequest =
  | { intent: "restart" }
  | { intent: "start"; email: string }
  | { intent: "verify"; challengeId: string; code: string }
  | { intent: "invalid"; error: string };

const maxEmailLength = 254;
const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const challengeIdPattern =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const codePattern = /^\d{6}$/;

const invalidRequestMessage = "The request is invalid.";
const invalidEmailMessage = "Enter a valid email address.";
const invalidCodeMessage = "Enter the six-digit verification code.";

export function readEmailChallenge(
  payload: EmailChallengePayload | undefined,
): EmailChallenge {
  return {
    id: requiredString(payload?.id),
    maskedEmail: requiredString(payload?.masked_email),
    expiresAt: requiredTimestamp(payload?.expires_at),
    resendAfter: requiredTimestamp(payload?.resend_after),
  };
}

/** Reads the form of either step. An invalid field comes back as a message for the visitor. */
export function readEmailCodeForm(formData: FormData): EmailCodeRequest {
  switch (formData.get("intent")) {
    case "restart":
      return hasOnlyExpectedFormFields(formData, ["intent"])
        ? { intent: "restart" }
        : { intent: "invalid", error: invalidRequestMessage };
    case "start":
    case "resend":
      return hasOnlyExpectedFormFields(formData, ["intent", "email"])
        ? readEmail(textField(formData, "email").toLowerCase())
        : { intent: "invalid", error: invalidEmailMessage };
    case "verify":
      return hasOnlyExpectedFormFields(formData, [
        "intent",
        "challenge_id",
        "code",
      ])
        ? readCode(
            textField(formData, "challenge_id"),
            textField(formData, "code"),
          )
        : { intent: "invalid", error: invalidRequestMessage };
    default:
      return { intent: "invalid", error: invalidRequestMessage };
  }
}

function textField(formData: FormData, name: string): string {
  const value = formData.get(name);
  return typeof value === "string" ? value.trim() : "";
}

function readEmail(email: string): EmailCodeRequest {
  if (!email) {
    return { intent: "invalid", error: "Enter an email address." };
  }

  if (email.length > maxEmailLength || !emailPattern.test(email)) {
    return { intent: "invalid", error: invalidEmailMessage };
  }

  return { intent: "start", email };
}

function readCode(challengeId: string, code: string): EmailCodeRequest {
  if (!challengeIdPattern.test(challengeId)) {
    return {
      intent: "invalid",
      error:
        "The verification request is invalid. Request a new code and try again.",
    };
  }

  if (!codePattern.test(code)) {
    return { intent: "invalid", error: invalidCodeMessage };
  }

  return { intent: "verify", challengeId, code };
}

export function codeStep({ id, ...challenge }: EmailChallenge): EmailCodeState {
  return { phase: "code", challengeId: id, ...challenge };
}

/** Stays on the current step and shows an error. IAM may also say how long to wait for a new code. */
export function withError(
  state: EmailCodeState,
  error: string,
  retryAfterSeconds?: number,
): EmailCodeState {
  const failed = { ...state, error, retryAfterSeconds };
  if (failed.phase === "code" && retryAfterSeconds) {
    failed.resendAfter = new Date(
      Date.now() + retryAfterSeconds * 1_000,
    ).toISOString();
  }

  return failed;
}

/** Turns an IAM failure into a message, without repeating IAM's own wording. */
export function withIamError(
  state: EmailCodeState,
  error: unknown,
  unavailableMessage: string,
): EmailCodeState {
  if (!(error instanceof IamApiError)) {
    return withError(state, unavailableMessage);
  }

  switch (error.code) {
    case "INVALID_EMAIL":
      return withError(state, invalidEmailMessage);
    case "EMAIL_VERIFICATION_RATE_LIMITED":
      return withError(
        state,
        error.retryAfterSeconds
          ? `Please wait ${error.retryAfterSeconds} seconds before requesting another verification code.`
          : "Please wait before requesting another verification code.",
        error.retryAfterSeconds,
      );
    case "INVALID_CODE_FORMAT":
      return withError(state, invalidCodeMessage);
    case "INVALID_VERIFICATION_ID":
    case "INVALID_OR_EXPIRED_CODE":
      return withError(
        state,
        "The verification code is invalid or expired. Request a new code and try again.",
      );
    default:
      return withError(state, unavailableMessage);
  }
}
