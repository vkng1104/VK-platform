"use client";

import { useEffect, useId, useState, type RefObject } from "react";

import type { EmailCodeState } from "@/lib/email-code.server";

export interface EmailCodeFormProps {
  action: (formData: FormData) => void;
  /** Points at the input of the current step, so the parent can move focus to it. */
  inputRef: RefObject<HTMLInputElement | null>;
  note: string;
  onCancel?: () => void;
  pending: boolean;
  state: EmailCodeState;
  verifyLabel: string;
}

/** Asks for an email address, then for the code sent to it. */
export function EmailCodeForm({
  action,
  inputRef,
  note,
  onCancel,
  pending,
  state,
  verifyLabel,
}: Readonly<EmailCodeFormProps>) {
  const id = useId();
  const [email, setEmail] = useState("");
  const [now, setNow] = useState<number | null>(null);

  useEffect(() => {
    if (state.phase !== "code") {
      return;
    }

    const timeout = window.setTimeout(() => setNow(Date.now()), 0);
    const interval = window.setInterval(() => setNow(Date.now()), 1_000);
    return () => {
      window.clearTimeout(timeout);
      window.clearInterval(interval);
    };
  }, [state]);

  const errorId = `${id}-error`;
  const errorMessage = state.error && (
    <p className="mt-3 text-sm text-rose-300" id={errorId} role="alert">
      {state.error}
    </p>
  );

  if (state.phase === "email") {
    return (
      <form action={action} className="mt-7" noValidate>
        <input name="intent" type="hidden" value="start" />
        <label
          className="block text-sm font-medium text-slate-200"
          htmlFor={`${id}-email`}
        >
          Email address
        </label>
        <input
          aria-describedby={state.error ? errorId : undefined}
          aria-invalid={state.error ? true : undefined}
          autoComplete="email"
          className="mt-2 w-full rounded-2xl border border-white/15 bg-slate-950 px-4 py-3 text-white outline-none transition placeholder:text-slate-600 focus:border-sky-300 focus:ring-2 focus:ring-sky-300/20"
          id={`${id}-email`}
          maxLength={254}
          name="email"
          onChange={(event) => setEmail(event.target.value)}
          placeholder="you@example.com"
          ref={inputRef}
          required
          type="email"
          value={email}
        />
        {errorMessage}
        <p className="mt-4 text-sm leading-6 text-slate-400">{note}</p>
        <div className="mt-7 flex flex-wrap justify-end gap-3">
          {onCancel && (
            <button
              className="rounded-full border border-white/15 px-5 py-2.5 text-sm font-medium text-slate-200 transition hover:border-white/30 hover:text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300"
              onClick={onCancel}
              type="button"
            >
              Cancel
            </button>
          )}
          <button
            className="rounded-full bg-sky-300 px-5 py-2.5 text-sm font-semibold text-slate-950 transition hover:bg-sky-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300 disabled:cursor-wait disabled:opacity-60"
            disabled={pending}
            type="submit"
          >
            {pending ? "Sending code…" : "Send code"}
          </button>
        </div>
      </form>
    );
  }

  const resendSeconds =
    now === null
      ? 1
      : Math.max(0, Math.ceil((Date.parse(state.resendAfter) - now) / 1_000));

  return (
    <div className="mt-7">
      <form action={action} noValidate>
        <input name="intent" type="hidden" value="verify" />
        <input name="challenge_id" type="hidden" value={state.challengeId} />
        <label
          className="block text-sm font-medium text-slate-200"
          htmlFor={`${id}-code`}
        >
          Verification code
        </label>
        <input
          aria-describedby={state.error ? errorId : undefined}
          aria-invalid={state.error ? true : undefined}
          autoComplete="one-time-code"
          className="mt-2 w-full rounded-2xl border border-white/15 bg-slate-950 px-4 py-3 font-mono text-lg tracking-[0.3em] text-white outline-none transition placeholder:tracking-normal placeholder:text-slate-600 focus:border-sky-300 focus:ring-2 focus:ring-sky-300/20"
          id={`${id}-code`}
          inputMode="numeric"
          maxLength={6}
          name="code"
          pattern="[0-9]{6}"
          placeholder="123456"
          ref={inputRef}
          required
          type="text"
        />
        {errorMessage}
        <button
          className="mt-6 w-full rounded-full bg-sky-300 px-5 py-2.5 text-sm font-semibold text-slate-950 transition hover:bg-sky-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300 disabled:cursor-wait disabled:opacity-60"
          disabled={pending}
          type="submit"
        >
          {pending ? "Verifying…" : verifyLabel}
        </button>
      </form>

      <div className="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-white/10 pt-5">
        <form action={action}>
          <input name="intent" type="hidden" value="restart" />
          <button
            className="text-sm text-slate-400 underline decoration-white/20 underline-offset-4 hover:text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300"
            disabled={pending}
            type="submit"
          >
            Use another email
          </button>
        </form>
        <form action={action}>
          <input name="intent" type="hidden" value="resend" />
          <input name="email" type="hidden" value={email} />
          <button
            className="text-sm text-sky-300 underline decoration-sky-300/30 underline-offset-4 hover:text-sky-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-300 disabled:cursor-not-allowed disabled:text-slate-600 disabled:no-underline"
            disabled={pending || resendSeconds > 0 || !email}
            type="submit"
          >
            {resendSeconds > 0 ? `Resend in ${resendSeconds}s` : "Resend code"}
          </button>
        </form>
      </div>
    </div>
  );
}
