"use server";

import { redirect } from "next/navigation";

import {
  codeStep,
  readEmailCodeForm,
  withError,
  withIamError,
  type EmailCodeState,
} from "@/lib/email-code.server";
import { IamApiError, logIamFailure } from "@/lib/iam-api.server";

import {
  createSession,
  endSession,
  startSignIn,
  verifySignInCode,
} from "./api.server";
import { needsRefresh, refreshSession } from "./refresh.server";
import { clearSession, readSession, writeSession } from "./session.server";
import { authSettings } from "./settings.server";

const unavailableMessage =
  "Sign-in is not available right now. Please try again later.";
const startOverMessage =
  "Sign-in could not be completed. Request a new code and try again.";

export async function signIn(
  state: EmailCodeState,
  formData: FormData,
): Promise<EmailCodeState> {
  const request = readEmailCodeForm(formData);
  if (request.intent === "invalid") {
    return withError(state, request.error);
  }
  if (request.intent === "restart") {
    return { phase: "email" };
  }

  const settings = authSettings();
  if (!settings) {
    return withError(state, unavailableMessage);
  }

  let grant: string;
  try {
    if (request.intent === "start") {
      return codeStep(await startSignIn(request.email));
    }

    grant = await verifySignInCode(request.challengeId, request.code);
  } catch (error) {
    if (
      error instanceof IamApiError &&
      error.code === "AUTHENTICATION_FAILED"
    ) {
      return { phase: "email", error: startOverMessage };
    }

    return withIamError(state, error, unavailableMessage);
  }

  try {
    const session = await createSession(grant, settings);
    await writeSession(session, settings.sessionKey);
  } catch (error) {
    // IAM has accepted the code, so it cannot be entered again.
    logIamFailure("Sign-in failed after the code was accepted", error);
    return { phase: "email", error: startOverMessage };
  }

  redirect("/account");
}

export async function signOut(): Promise<void> {
  const settings = authSettings();
  const session = await readSession();

  if (settings && session) {
    try {
      const { accessToken } = needsRefresh(session)
        ? await refreshSession(session, settings)
        : session;
      await endSession(accessToken);
    } catch (error) {
      // This browser is signed out either way. IAM's own session then lasts until it expires.
      logIamFailure("IAM did not end the session at sign-out", error);
    }
  }

  await clearSession();
  redirect("/");
}
