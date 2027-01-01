"use client";

import { useActionState, useEffect, useRef } from "react";

import { signIn } from "@/features/auth/actions";
import type { EmailCodeState } from "@/lib/email-code.server";

import { EmailCodeForm } from "./EmailCodeForm";

const initialState: EmailCodeState = { phase: "email" };

export function SignInForm() {
  const [state, formAction, pending] = useActionState(signIn, initialState);
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (state !== initialState) {
      inputRef.current?.focus();
    }
  }, [state]);

  return (
    <section className="mt-12 max-w-xl rounded-3xl border border-white/10 bg-white/[0.035] p-6 sm:p-9">
      <p className="leading-7 text-slate-300">
        {state.phase === "email"
          ? "Enter your email address. We will send you a six-digit code."
          : `Enter the code sent to ${state.maskedEmail}. The code expires after five minutes.`}
      </p>
      <EmailCodeForm
        action={formAction}
        inputRef={inputRef}
        note="Your first sign-in creates an account."
        pending={pending}
        state={state}
        verifyLabel="Sign in"
      />
    </section>
  );
}
