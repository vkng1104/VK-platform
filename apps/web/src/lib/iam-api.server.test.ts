import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("server-only", () => ({}));

import {
  IamApiError,
  logIamFailure,
  postIamJson,
  requestIam,
} from "./iam-api.server";

const baseUrl = "https://iam.example.test";

describe("IAM requests", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
  });

  it("calls the configured IAM service and returns its redirects unfollowed", async () => {
    vi.stubEnv("IAM_BASE_URL", baseUrl);
    vi.stubEnv("API_BASE_URL", "https://api.example.test");
    const location = "https://web.example.test/callback?code=abc";
    const fetcher = vi.fn<typeof fetch>(
      async () => new Response(null, { status: 302, headers: { location } }),
    );

    const response = await requestIam("/oauth2/authorize", {}, { fetcher });

    expect(response.headers.get("location")).toBe(location);
    const [url, init] = fetcher.mock.calls[0];
    expect(url.toString()).toBe(`${baseUrl}/oauth2/authorize`);
    expect(init).toMatchObject({
      cache: "no-store",
      redirect: "manual",
      signal: expect.any(AbortSignal),
    });
  });

  it("maps safe error metadata and Retry-After", async () => {
    const fetcher = vi.fn<typeof fetch>(async () =>
      Response.json(
        {
          code: "EMAIL_VERIFICATION_RATE_LIMITED",
          message: "Please wait before requesting another verification code.",
          request_id: "request-123",
          retryable: true,
        },
        { status: 429, headers: { "Retry-After": "45" } },
      ),
    );

    const request = postIamJson("/path", {}, { baseUrl, fetcher });

    await expect(request).rejects.toBeInstanceOf(IamApiError);
    await expect(request).rejects.toMatchObject({
      status: 429,
      code: "EMAIL_VERIFICATION_RATE_LIMITED",
      requestId: "request-123",
      retryable: true,
      retryAfterSeconds: 45,
    });
  });

  it.each([
    [
      "an OAuth error",
      Response.json({ error: "invalid_grant" }, { status: 400 }),
      { status: 400, code: "invalid_grant" },
    ],
    [
      "a body that is not JSON",
      new Response("upstream unavailable", { status: 502 }),
      { status: 502, code: "IAM_REQUEST_FAILED", retryable: false },
    ],
  ])("maps %s", async (_name, response, expected) => {
    await expect(
      requestIam("/path", {}, { baseUrl, fetcher: async () => response }),
    ).rejects.toMatchObject(expected);
  });

  it("logs the kind of failure but never its text", () => {
    const warn = vi.spyOn(console, "warn").mockImplementation(() => {});

    logIamFailure("It failed", new SyntaxError("token-canary is not JSON"));
    logIamFailure(
      "It failed",
      new TypeError("fetch failed", { cause: { code: "ECONNREFUSED" } }),
    );
    logIamFailure(
      "It failed",
      new IamApiError({
        status: 503,
        code: "IAM_REQUEST_FAILED",
        message: "token-canary",
        requestId: "request-123",
        retryable: true,
      }),
    );

    expect(warn.mock.calls).toEqual([
      ["It failed", { error: "SyntaxError", cause: undefined }],
      ["It failed", { error: "TypeError", cause: "ECONNREFUSED" }],
      [
        "It failed",
        { status: 503, code: "IAM_REQUEST_FAILED", request_id: "request-123" },
      ],
    ]);
  });
});
