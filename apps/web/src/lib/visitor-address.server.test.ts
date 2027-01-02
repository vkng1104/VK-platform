import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ headers: vi.fn() }));

vi.mock("server-only", () => ({}));
vi.mock("next/headers", () => ({ headers: mocks.headers }));

import { readVisitorAddress, visitorHeaders } from "./visitor-address.server";

const authorization = `Basic ${Buffer.from("web:client-secret").toString("base64")}`;

describe("readVisitorAddress", () => {
  it.each([
    ["no trusted proxy", "203.0.113.7", 0, undefined],
    ["a missing header", null, 1, undefined],
    ["one proxy", "203.0.113.7", 1, "203.0.113.7"],
    ["one proxy and a forged entry", "10.0.0.1, 203.0.113.7", 1, "203.0.113.7"],
    [
      "two proxies and a forged entry",
      "10.0.0.1, 203.0.113.7, 198.51.100.2",
      2,
      "203.0.113.7",
    ],
    ["fewer entries than proxies", "203.0.113.7", 2, undefined],
    ["an IPv6 address", "2001:db8::7", 1, "2001:db8::7"],
    ["an address with a port", "203.0.113.7:4711", 1, undefined],
    ["a malformed entry", "203.0.113.7, unknown", 1, undefined],
    ["an empty entry", "203.0.113.7, ", 1, undefined],
  ])("handles %s", (_, forwardedFor, hops, expected) => {
    expect(readVisitorAddress(forwardedFor, hops)).toBe(expected);
  });
});

describe("visitorHeaders", () => {
  beforeEach(() => {
    vi.stubEnv("IAM_BFF_CLIENT_ID", "web");
    vi.stubEnv("IAM_BFF_CLIENT_SECRET", "client-secret");
    vi.stubEnv("WEB_TRUSTED_PROXY_HOPS", "1");
    mocks.headers.mockResolvedValue(
      new Headers({ "x-forwarded-for": "10.0.0.1, 203.0.113.7" }),
    );
  });

  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
  });

  it("sends the visitor's address with this server's credentials", async () => {
    await expect(visitorHeaders()).resolves.toEqual({
      authorization,
      "x-visitor-address": "203.0.113.7",
    });
  });

  it.each(["", "0"])(
    "sends only the credentials when the trusted hops are %j",
    async (hops) => {
      vi.stubEnv("WEB_TRUSTED_PROXY_HOPS", hops);

      await expect(visitorHeaders()).resolves.toEqual({ authorization });
    },
  );

  it.each(["one", "-1", "1.5"])(
    "trusts no proxy and warns when the hops are %j",
    async (hops) => {
      const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
      vi.stubEnv("WEB_TRUSTED_PROXY_HOPS", hops);

      await expect(visitorHeaders()).resolves.toEqual({ authorization });
      expect(warn).toHaveBeenCalledOnce();
    },
  );

  it.each(["IAM_BFF_CLIENT_ID", "IAM_BFF_CLIENT_SECRET"])(
    "sends nothing without %s",
    async (name) => {
      vi.stubEnv(name, "");

      await expect(visitorHeaders()).resolves.toEqual({});
    },
  );
});
