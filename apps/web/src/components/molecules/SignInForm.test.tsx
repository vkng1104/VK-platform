import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ state: undefined as unknown }));

vi.mock("react", async (importOriginal) => ({
  ...(await importOriginal<typeof import("react")>()),
  useActionState: () => [mocks.state, vi.fn(), false],
}));
vi.mock("@/features/auth/actions", () => ({ signIn: vi.fn() }));

import { SignInForm } from "./SignInForm";

describe("SignInForm", () => {
  it("asks for the code that was sent", () => {
    mocks.state = {
      phase: "code",
      challengeId: "123e4567-e89b-42d3-a456-426614174000",
      maskedEmail: "r******r@example.com",
      expiresAt: "2026-12-26T01:05:00Z",
      resendAfter: "2026-12-26T01:01:00Z",
    };

    const markup = renderToStaticMarkup(<SignInForm />);

    expect(markup).toContain("r******r@example.com");
    expect(markup).toContain('autoComplete="one-time-code"');
    expect(markup).toContain(">Sign in<");
  });

  it("links an error to its field", () => {
    mocks.state = { phase: "email", error: "Enter a valid email address." };

    const markup = renderToStaticMarkup(<SignInForm />);
    const errorId = /aria-describedby="([^"]+)"/.exec(markup)?.[1];

    expect(markup).toContain('aria-invalid="true"');
    expect(markup).toContain(
      `id="${errorId}" role="alert">Enter a valid email address.`,
    );
  });
});
