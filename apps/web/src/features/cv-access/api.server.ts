import "server-only";

import {
  readEmailChallenge,
  type EmailChallenge,
  type EmailChallengePayload,
} from "@/lib/email-code.server";
import {
  postIamJson,
  requiredString,
  requiredTimestamp,
  type IamRequestOptions,
} from "@/lib/iam-api.server";
import { visitorHeaders } from "@/lib/visitor-address.server";

export const cvVerificationPurpose = "restricted_resource_access" as const;

interface StartVerificationEnvelope {
  verification?: EmailChallengePayload;
}

interface VerifyVerificationEnvelope {
  verification?: {
    id?: unknown;
    purpose?: unknown;
    verified_at?: unknown;
  };
}

export interface CompletedEmailVerification {
  id: string;
  purpose: typeof cvVerificationPurpose;
  verifiedAt: string;
}

export async function startEmailVerification(
  email: string,
  options?: IamRequestOptions,
): Promise<EmailChallenge> {
  const payload = await postIamJson<StartVerificationEnvelope>(
    "/api/v1/email-verifications",
    { email, purpose: cvVerificationPurpose },
    { ...options, headers: await visitorHeaders() },
  );

  return readEmailChallenge(payload.verification);
}

export async function verifyEmailVerification(
  id: string,
  code: string,
  options?: IamRequestOptions,
): Promise<CompletedEmailVerification> {
  const { verification } = await postIamJson<VerifyVerificationEnvelope>(
    `/api/v1/email-verifications/${encodeURIComponent(id)}/verify`,
    { code },
    options,
  );

  const purpose = requiredString(verification?.purpose);
  if (purpose !== cvVerificationPurpose) {
    throw new Error("IAM verified the code for an unexpected purpose");
  }

  return {
    id: requiredString(verification?.id),
    purpose,
    verifiedAt: requiredTimestamp(verification?.verified_at),
  };
}
