import "server-only";

import { isIP } from "node:net";

import { headers } from "next/headers";

import { basicAuthorization } from "./iam-api.server";

/**
 * Picks the visitor's address out of `x-forwarded-for`.
 *
 * Each trusted proxy adds the address it was called from on the right, so the visitor is `hops`
 * entries from the right. Anything further left may have been typed by the visitor.
 */
export function readVisitorAddress(
  forwardedFor: string | null,
  hops: number,
): string | undefined {
  if (!forwardedFor || hops < 1) {
    return undefined;
  }

  const address = forwardedFor.split(",").at(-hops)?.trim();
  return address && isIP(address) ? address : undefined;
}

/**
 * Tells IAM which visitor a code is requested for, so that each visitor has their own limit.
 * IAM believes the address only when it comes with this server's own credentials.
 */
export async function visitorHeaders(): Promise<Record<string, string>> {
  const clientId = process.env.IAM_BFF_CLIENT_ID;
  const clientSecret = process.env.IAM_BFF_CLIENT_SECRET;
  if (!clientId || !clientSecret) {
    return {};
  }

  const address = readVisitorAddress(
    (await headers()).get("x-forwarded-for"),
    trustedProxyHops(),
  );
  return {
    authorization: basicAuthorization(clientId, clientSecret),
    ...(address && { "x-visitor-address": address }),
  };
}

function trustedProxyHops(): number {
  const value = process.env.WEB_TRUSTED_PROXY_HOPS?.trim() || "0";
  if (!/^\d$/.test(value)) {
    console.warn("WEB_TRUSTED_PROXY_HOPS must be a number from 0 to 9");
    return 0;
  }

  return Number(value);
}
