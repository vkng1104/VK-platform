import { redirect } from "next/navigation";
import type { NextRequest } from "next/server";

import { needsRefresh, refreshSession } from "@/features/auth/refresh.server";
import {
  clearSession,
  readSession,
  writeSession,
} from "@/features/auth/session.server";
import { authSettings } from "@/features/auth/settings.server";
import { IamApiError, logIamFailure } from "@/lib/iam-api.server";

const returnPaths = ["/account"];
const newTokenMs = 60_000;

/** Renews the tokens for a page, which cannot set cookies itself, and sends the browser back. */
export async function GET(request: NextRequest): Promise<Response> {
  const parameters = request.nextUrl.searchParams;
  const returnTo = parameters.get("return_to") ?? "";
  if (!returnPaths.includes(returnTo)) {
    return new Response("Unknown return path", { status: 400 });
  }

  // After a click on a link, Next's router fetches this URL itself, and redirects from here would
  // freeze the page. Given an empty answer, the router opens this URL as a normal page load.
  if (request.headers.get("sec-fetch-mode") === "cors") {
    return new Response(null, { status: 204 });
  }

  const settings = authSettings();
  const session = await readSession();
  if (!settings || !session) {
    redirect("/sign-in");
  }

  // The API refused exactly this token. If not, another tab may have renewed it in the meantime.
  const rejected = parameters.get("rejected") === String(session.obtainedAt);
  if (!rejected && !needsRefresh(session)) {
    redirect(returnTo);
  }
  if (rejected && Date.now() - session.obtainedAt < newTokenMs) {
    // The API refuses even a new token, so another one would only repeat this.
    await clearSession();
    redirect("/sign-in");
  }

  let destination = returnTo;
  try {
    const renewed = await refreshSession(session, settings);
    await writeSession(renewed, settings.sessionKey);
  } catch (error) {
    if (error instanceof IamApiError && error.code === "invalid_grant") {
      await clearSession();
      destination = "/sign-in";
    } else {
      logIamFailure("IAM did not renew the tokens", error);
      destination = `${returnTo}?refresh_failed_at=${Date.now()}`;
    }
  }

  redirect(destination);
}
