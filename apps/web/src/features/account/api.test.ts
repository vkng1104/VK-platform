import { describe, expect, it, vi } from "vitest";

import { getCurrentAccount } from "./api";

describe("account API", () => {
  it("loads the account that owns the access token", async () => {
    const account = {
      id: "0197a7c0-0000-7000-8000-000000000001",
      session_id: "0197a7c0-0000-7000-8000-000000000002",
      authentication_methods: ["email_otp"],
    };
    const fetcher = vi.fn<typeof fetch>(async () => Response.json({ account }));

    await expect(
      getCurrentAccount("access-token", {
        baseUrl: "https://api.example.test",
        fetcher,
      }),
    ).resolves.toEqual(account);

    const [url, init] = fetcher.mock.calls[0];
    expect(url.toString()).toBe("https://api.example.test/api/v1/me");
    expect(init?.headers).toMatchObject({
      authorization: "Bearer access-token",
    });
  });
});
