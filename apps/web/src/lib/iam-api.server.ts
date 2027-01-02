import "server-only";

const defaultIamBaseUrl = "http://localhost:8081";
const defaultTimeoutMs = 5_000;

export interface IamRequestOptions {
  baseUrl?: string;
  fetcher?: typeof fetch;
  headers?: Record<string, string>;
  timeoutMs?: number;
}

interface IamErrorPayload {
  code?: unknown;
  error?: unknown;
  message?: unknown;
  request_id?: unknown;
  retryable?: unknown;
}

export class IamApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly requestId?: string;
  readonly retryable: boolean;
  readonly retryAfterSeconds?: number;

  constructor({
    status,
    code,
    message,
    requestId,
    retryable,
    retryAfterSeconds,
  }: {
    status: number;
    code: string;
    message: string;
    requestId?: string;
    retryable: boolean;
    retryAfterSeconds?: number;
  }) {
    super(message);
    this.name = "IamApiError";
    this.status = status;
    this.code = code;
    this.requestId = requestId;
    this.retryable = retryable;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

export function requiredString(value: unknown): string {
  if (typeof value !== "string" || value.trim() === "") {
    throw new Error("IAM returned an invalid response");
  }

  return value;
}

export function requiredTimestamp(value: unknown): string {
  const timestamp = requiredString(value);
  if (Number.isNaN(Date.parse(timestamp))) {
    throw new Error("IAM returned an invalid response");
  }

  return timestamp;
}

function retryAfterSeconds(response: Response): number | undefined {
  const value = response.headers.get("retry-after");
  if (!value || !/^\d+$/.test(value)) {
    return undefined;
  }

  const seconds = Number(value);
  return Number.isSafeInteger(seconds) && seconds > 0 ? seconds : undefined;
}

async function readIamError(response: Response): Promise<IamApiError> {
  let payload: IamErrorPayload = {};
  try {
    payload = (await response.json()) as IamErrorPayload;
  } catch {
    // Use the safe defaults below when the body is not JSON.
  }

  // IAM's own endpoints name the problem in `code`, its OAuth endpoints in `error`.
  const code = payload.code ?? payload.error;
  return new IamApiError({
    status: response.status,
    code: typeof code === "string" ? code : "IAM_REQUEST_FAILED",
    message:
      typeof payload.message === "string"
        ? payload.message
        : "The IAM request failed.",
    requestId:
      typeof payload.request_id === "string" ? payload.request_id : undefined,
    retryable: payload.retryable === true,
    retryAfterSeconds: retryAfterSeconds(response),
  });
}

/** Sends one request to IAM and throws an IamApiError when IAM refuses it. */
export async function requestIam(
  path: string,
  init: RequestInit,
  {
    baseUrl = process.env.IAM_BASE_URL ?? defaultIamBaseUrl,
    fetcher = fetch,
    timeoutMs = defaultTimeoutMs,
  }: IamRequestOptions = {},
): Promise<Response> {
  const response = await fetcher(new URL(path, baseUrl), {
    ...init,
    cache: "no-store",
    // IAM answers a sign-in with a redirect that carries a code. The caller reads it.
    redirect: "manual",
    signal: AbortSignal.timeout(timeoutMs),
  });

  if (response.status >= 400) {
    throw await readIamError(response);
  }

  return response;
}

export async function postIamJson<T>(
  path: string,
  body: Record<string, string>,
  options?: IamRequestOptions,
): Promise<T> {
  const response = await requestIam(
    path,
    {
      method: "POST",
      headers: {
        accept: "application/json",
        "content-type": "application/json",
        ...options?.headers,
      },
      body: JSON.stringify(body),
    },
    options,
  );

  return (await response.json()) as T;
}

export function basicAuthorization(
  clientId: string,
  clientSecret: string,
): string {
  return `Basic ${Buffer.from(`${clientId}:${clientSecret}`).toString("base64")}`;
}

/** Logs what kind of failure it was, never its text: that could quote a response with tokens. */
export function logIamFailure(message: string, error: unknown): void {
  if (error instanceof IamApiError) {
    const { status, code, requestId } = error;
    console.warn(message, { status, code, request_id: requestId });
    return;
  }

  const { name, cause } = error instanceof Error ? error : new Error();
  // When IAM cannot be reached, the cause says why, for example ECONNREFUSED.
  console.warn(message, {
    error: name,
    cause: (cause as { code?: string })?.code,
  });
}
