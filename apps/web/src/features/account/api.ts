import { getJson, type ApiRequestOptions } from "@/lib/api";

export interface Account {
  id: string;
  session_id: string;
  authentication_methods: string[];
}

interface AccountEnvelope {
  account: Account;
}

export async function getCurrentAccount(
  accessToken: string,
  options: ApiRequestOptions = {},
): Promise<Account> {
  const payload = await getJson<AccountEnvelope>("/api/v1/me", {
    ...options,
    accessToken,
  });

  return payload.account;
}
