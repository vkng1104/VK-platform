const defaultApiBaseUrl = "http://localhost:8080";

type Fetcher = typeof fetch;

interface ErrorPayload {
  code?: string;
  message?: string;
}

export interface ApiRequestOptions {
  /** Sent to routes that need a signed-in account. */
  accessToken?: string;
  baseUrl?: string;
  fetcher?: Fetcher;
  timeoutMs?: number;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
  }
}

export async function getJson<T>(
  path: string,
  {
    accessToken,
    baseUrl = process.env.API_BASE_URL ?? defaultApiBaseUrl,
    fetcher = fetch,
    timeoutMs = 3000,
  }: ApiRequestOptions = {},
): Promise<T> {
  const response = await fetcher(new URL(path, baseUrl), {
    cache: "no-store",
    headers: {
      accept: "application/json",
      ...authorization(accessToken),
    },
    signal: AbortSignal.timeout(timeoutMs),
  });

  if (!response.ok) {
    const payload = await readErrorPayload(response);
    throw new ApiError(
      response.status,
      payload.code ?? "API_REQUEST_FAILED",
      payload.message ?? "The API request failed.",
    );
  }

  return (await response.json()) as T;
}

export async function postJson<TResponse, TBody>(
  path: string,
  body: TBody,
  {
    accessToken,
    baseUrl = process.env.API_BASE_URL ?? defaultApiBaseUrl,
    fetcher = fetch,
    timeoutMs = 7000,
  }: ApiRequestOptions = {},
): Promise<TResponse> {
  const response = await fetcher(new URL(path, baseUrl), {
    method: "POST",
    cache: "no-store",
    headers: {
      accept: "application/json",
      "content-type": "application/json",
      ...authorization(accessToken),
    },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs),
  });

  if (!response.ok) {
    const payload = await readErrorPayload(response);
    throw new ApiError(
      response.status,
      payload.code ?? "API_REQUEST_FAILED",
      payload.message ?? "The API request failed.",
    );
  }

  return (await response.json()) as TResponse;
}

function authorization(accessToken?: string): Record<string, string> {
  return accessToken ? { authorization: `Bearer ${accessToken}` } : {};
}

async function readErrorPayload(response: Response): Promise<ErrorPayload> {
  try {
    return (await response.json()) as ErrorPayload;
  } catch {
    return {};
  }
}
