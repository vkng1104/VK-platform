import type { Metadata } from "next";
import { redirect } from "next/navigation";

import { PageIntro } from "@/components/molecules/PageIntro";
import { AccountPanel } from "@/components/organisms/AccountPanel";
import { getCurrentAccount, type Account } from "@/features/account/api";
import { needsRefresh, refreshPath } from "@/features/auth/refresh.server";
import { readSession } from "@/features/auth/session.server";
import { ApiError } from "@/lib/api";

export const dynamic = "force-dynamic";

export const metadata: Metadata = {
  title: "Account",
  description: "Your VK Platform account.",
};

interface AccountPageProps {
  searchParams: Promise<{ refresh_failed_at?: string | string[] }>;
}

/** The refresh handler adds the time when IAM did not answer. Going back there at once would loop. */
function refreshJustFailed(failedAt: string | string[] | undefined): boolean {
  return Date.now() - Number(failedAt) < 10_000;
}

export default async function AccountPage({
  searchParams,
}: Readonly<AccountPageProps>) {
  const session = await readSession();
  if (!session) {
    redirect("/sign-in");
  }

  const canRefresh = !refreshJustFailed((await searchParams).refresh_failed_at);
  if (needsRefresh(session) && canRefresh) {
    redirect(refreshPath("/account"));
  }

  let account: Account | undefined;
  let rejected = false;
  try {
    account = await getCurrentAccount(session.accessToken);
  } catch (error) {
    rejected = error instanceof ApiError && error.status === 401;
  }
  if (rejected && canRefresh) {
    redirect(refreshPath("/account", session.obtainedAt));
  }

  return (
    <main className="mx-auto w-full max-w-4xl flex-1 px-6 py-16 sm:px-10 sm:py-24 lg:px-12">
      <PageIntro
        description="You are signed in to VK Platform."
        eyebrow="Signed in"
        title="Account"
      />
      <AccountPanel account={account} />
    </main>
  );
}
