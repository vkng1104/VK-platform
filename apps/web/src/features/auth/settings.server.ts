import "server-only";

export interface AuthSettings {
  audience: string;
  clientId: string;
  clientSecret: string;
  redirectUri: string;
  sessionKey: Buffer;
}

const sessionKeyBytes = 32;

/** Undefined when a setting is missing. Sign-in is then off, and the rest of the site still works. */
export function authSettings(): AuthSettings | undefined {
  const audience = process.env.IAM_AUTHENTICATION_AUDIENCE;
  const clientId = process.env.IAM_BFF_CLIENT_ID;
  const clientSecret = process.env.IAM_BFF_CLIENT_SECRET;
  const redirectUri = process.env.IAM_OAUTH_BFF_REDIRECT_URI;
  const sessionKey = Buffer.from(process.env.WEB_SESSION_KEY ?? "", "base64");

  if (
    !audience ||
    !clientId ||
    !clientSecret ||
    !redirectUri ||
    sessionKey.length !== sessionKeyBytes
  ) {
    return undefined;
  }

  return { audience, clientId, clientSecret, redirectUri, sessionKey };
}
