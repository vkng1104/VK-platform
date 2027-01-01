import Link from "next/link";

import type { Account } from "@/features/account/api";
import { signOut } from "@/features/auth/actions";

export interface AccountPanelProps {
  /** Missing when the account could not be loaded. */
  account?: Account;
}

export function AccountPanel({ account }: Readonly<AccountPanelProps>) {
  return (
    <section className="mt-12 max-w-2xl rounded-3xl border border-white/10 bg-white/[0.035] p-6 sm:p-9">
      {account ? (
        <dl>
          <dt className="text-sm font-medium text-slate-400">Account ID</dt>
          <dd className="mt-2 break-all font-mono text-slate-100">
            {account.id}
          </dd>
        </dl>
      ) : (
        <p className="leading-7 text-slate-300">
          Your account is not available right now. You are still signed in.{" "}
          <Link
            className="text-sky-300 underline decoration-sky-300/30 underline-offset-4 hover:text-sky-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300"
            href="/account"
            prefetch={false}
          >
            Try again
          </Link>
        </p>
      )}
      <form action={signOut} className="mt-8 border-t border-white/10 pt-6">
        <button
          className="rounded-full border border-white/15 px-5 py-2.5 text-sm font-medium text-slate-200 transition hover:border-white/30 hover:text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300"
          type="submit"
        >
          Sign out
        </button>
      </form>
    </section>
  );
}
