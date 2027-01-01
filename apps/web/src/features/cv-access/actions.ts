"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";

import {
  codeStep,
  readEmailCodeForm,
  withError,
  withIamError,
  type EmailCodeState,
} from "@/lib/email-code.server";

import { startEmailVerification, verifyEmailVerification } from "./api.server";
import { getCvDriveUrl } from "./cv-link.server";
import {
  createCvAccessToken,
  cvAccessCookieName,
  cvAccessDurationSeconds,
  isAccessSecretConfigured,
} from "./session.server";

interface VerifiedState {
  phase: "verified";
  cvUrl: string;
}

export type CvAccessActionState = EmailCodeState | VerifiedState;

const unavailableMessage =
  "CV access is not available right now. Please try again later.";

function accessConfiguration(): { cvUrl: string; secret: string } | null {
  const secret = process.env.CV_ACCESS_SECRET;
  if (!isAccessSecretConfigured(secret)) {
    return null;
  }

  try {
    return { cvUrl: getCvDriveUrl(), secret };
  } catch {
    return null;
  }
}

export async function requestCvAccess(
  previousState: CvAccessActionState,
  formData: FormData,
): Promise<CvAccessActionState> {
  const state: EmailCodeState =
    previousState.phase === "verified" ? { phase: "email" } : previousState;

  const request = readEmailCodeForm(formData);
  if (request.intent === "invalid") {
    return withError(state, request.error);
  }
  if (request.intent === "restart") {
    return { phase: "email" };
  }

  const configuration = accessConfiguration();
  if (!configuration) {
    return withError(state, unavailableMessage);
  }

  try {
    if (request.intent === "start") {
      return codeStep(await startEmailVerification(request.email));
    }

    const verification = await verifyEmailVerification(
      request.challengeId,
      request.code,
    );
    if (verification.id !== request.challengeId) {
      return withError(state, unavailableMessage);
    }
  } catch (error) {
    return withIamError(state, error, unavailableMessage);
  }

  const cookieStore = await cookies();
  cookieStore.set({
    name: cvAccessCookieName,
    value: createCvAccessToken(configuration.secret),
    httpOnly: true,
    maxAge: cvAccessDurationSeconds,
    path: "/cv",
    sameSite: "lax",
    secure: process.env.NODE_ENV === "production",
  });

  return { phase: "verified", cvUrl: configuration.cvUrl };
}

export async function clearCvAccess(): Promise<void> {
  const cookieStore = await cookies();
  cookieStore.delete({ name: cvAccessCookieName, path: "/cv" });
  redirect("/cv");
}
