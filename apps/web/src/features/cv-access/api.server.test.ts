import { describe, expect, it, vi } from "vitest";

const visitorHeaders = vi.hoisted(() => ({
  authorization: "Basic credentials",
  "x-visitor-address": "203.0.113.7",
}));

vi.mock("server-only", () => ({}));
vi.mock("@/lib/visitor-address.server", () => ({
  visitorHeaders: async () => visitorHeaders,
}));

import {
  cvVerificationPurpose,
  startEmailVerification,
  verifyEmailVerification,
} from "./api.server";

const baseUrl = "https://api.example.test";
const challengeID = "123e4567-e89b-42d3-a456-426614174000";

describe("CV email verification API", () => {
  it("starts a purpose-bound challenge with the exact wire contract", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json(
        {
          verification: {
            id: challengeID,
            masked_email: "r******r@example.com",
            expires_at: "2026-10-07T01:05:00Z",
            resend_after: "2026-10-07T01:01:00Z",
          },
        },
        { status: 202 },
      ),
    );

    await expect(
      startEmailVerification("reviewer@example.com", {
        baseUrl,
        fetcher: fetcher as typeof fetch,
      }),
    ).resolves.toEqual({
      id: challengeID,
      maskedEmail: "r******r@example.com",
      expiresAt: "2026-10-07T01:05:00Z",
      resendAfter: "2026-10-07T01:01:00Z",
    });

    const [url, options] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(`${baseUrl}/api/v1/email-verifications`);
    expect(options).toMatchObject({
      method: "POST",
      cache: "no-store",
      headers: visitorHeaders,
      body: JSON.stringify({
        email: "reviewer@example.com",
        purpose: cvVerificationPurpose,
      }),
    });
  });

  it("verifies a challenge and requires the expected purpose", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json({
        verification: {
          id: challengeID,
          purpose: cvVerificationPurpose,
          verified_at: "2026-10-07T01:02:00Z",
        },
      }),
    );

    await expect(
      verifyEmailVerification(challengeID, "123456", {
        baseUrl,
        fetcher: fetcher as typeof fetch,
      }),
    ).resolves.toEqual({
      id: challengeID,
      purpose: cvVerificationPurpose,
      verifiedAt: "2026-10-07T01:02:00Z",
    });

    const [url, options] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(
      `${baseUrl}/api/v1/email-verifications/${challengeID}/verify`,
    );
    expect(options).toMatchObject({
      method: "POST",
      body: JSON.stringify({ code: "123456" }),
    });
  });

  it("rejects a successful response with another purpose", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json({
        verification: {
          id: challengeID,
          purpose: "another_flow",
          verified_at: "2026-10-07T01:02:00Z",
        },
      }),
    );

    await expect(
      verifyEmailVerification(challengeID, "123456", {
        baseUrl,
        fetcher: fetcher as typeof fetch,
      }),
    ).rejects.toThrow("unexpected purpose");
  });
});
