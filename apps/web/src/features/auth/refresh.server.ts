import "server-only";

import { refreshTokens } from "./api.server";
import type { Session } from "./session.server";
import type { AuthSettings } from "./settings.server";

const refreshBeforeExpiryMs = 30_000;
const rememberMs = 60_000;

// Next.js can load this file once per bundle, so the calls are kept on globalThis to share them.
const shared = globalThis as typeof globalThis & {
  vkSessionRefreshes?: Map<string, Promise<Session>>;
};
const refreshes = (shared.vkSessionRefreshes ??= new Map());

export function needsRefresh(session: Session, now = Date.now()): boolean {
  return session.accessTokenExpiresAt - now < refreshBeforeExpiryMs;
}

/**
 * Where a page sends the browser for new tokens, since a page cannot set cookies itself.
 * `rejectedAt` is the `obtainedAt` of a token that the API refused before it expired.
 */
export function refreshPath(returnTo: string, rejectedAt?: number): string {
  const parameters = new URLSearchParams({ return_to: returnTo });
  if (rejectedAt !== undefined) {
    parameters.set("rejected", String(rejectedAt));
  }

  return `/api/auth/refresh?${parameters}`;
}

/**
 * Gets new tokens. IAM ends a session whose refresh token is used twice, so requests with the same
 * token share one call. Its result is kept for a minute, for a second tab or a lost response.
 * This works within one server process: a second web instance needs a shared store first.
 */
export function refreshSession(
  session: Session,
  settings: AuthSettings,
): Promise<Session> {
  const { refreshToken, expiresAt } = session;
  const existing = refreshes.get(refreshToken);
  if (existing) {
    return existing;
  }

  const refresh = refreshTokens(refreshToken, settings).then((tokens) => ({
    ...tokens,
    expiresAt,
  }));
  refreshes.set(refreshToken, refresh);
  refresh.then(
    () => setTimeout(() => refreshes.delete(refreshToken), rememberMs).unref(),
    () => refreshes.delete(refreshToken),
  );

  return refresh;
}
