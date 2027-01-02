import type { Metadata } from "next";
import { redirect } from "next/navigation";

import { PageIntro } from "@/components/molecules/PageIntro";
import { SignInForm } from "@/components/molecules/SignInForm";
import { readSession } from "@/features/auth/session.server";
import { authSettings } from "@/features/auth/settings.server";

export const dynamic = "force-dynamic";

export const metadata: Metadata = {
  title: "Sign in",
  description: "Sign in with a code sent to your email address.",
};

export default async function SignInPage() {
  if (await readSession()) {
    redirect("/account");
  }

  return (
    <main className="mx-auto w-full max-w-4xl flex-1 px-6 py-16 sm:px-10 sm:py-24 lg:px-12">
      <PageIntro
        description="We email you a code each time, so there is no password to remember."
        eyebrow="Account"
        title="Sign in"
      />
      {authSettings() ? (
        <SignInForm />
      ) : (
        <p className="mt-12 text-slate-300">
          Sign-in is not available right now.
        </p>
      )}
    </main>
  );
}
