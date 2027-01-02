package com.vkplatform.iam.verification.application.port.out;

/** Another start stored an active challenge for the same email and purpose first. */
public final class ActiveChallengeExistsException extends RuntimeException {
    public ActiveChallengeExistsException(Throwable cause) {
        super("the email already has an active verification challenge", cause);
    }
}
