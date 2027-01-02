package com.vkplatform.iam.verification.application.port.out;

import com.vkplatform.iam.verification.domain.VerificationChallenge;
import com.vkplatform.iam.verification.domain.VerificationPurpose;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface EmailVerificationChallengeRepository {
    /** Locks the challenge row until the caller's transaction ends. */
    Optional<VerificationChallenge> findLockedById(UUID id);

    /**
     * @throws ActiveChallengeExistsException when the email already has an active challenge of this
     *         purpose. The transaction can only roll back then.
     */
    void create(VerificationChallenge challenge);

    /**
     * Invalidates the email's challenges of the purpose that are neither verified nor invalidated
     * yet, with the supplied time.
     *
     * @return the number of challenges invalidated by this invocation
     */
    int invalidateActive(byte[] emailFingerprint, VerificationPurpose purpose, Instant invalidatedAt);

    /** Marks a pending, not invalidated challenge as sent. Fails when the challenge is in any other state. */
    void markSent(UUID id, Instant sentAt);

    /** Marks a pending challenge's delivery as failed. Fails when the challenge is in any other state. */
    void markFailed(UUID id);

    /** Stores a failed attempt the caller applied. The challenge row is locked before it is written. */
    void recordFailedAttempt(VerificationChallenge failed);

    /** Stores a verification the caller applied. The challenge row is locked before it is written. */
    void recordVerification(VerificationChallenge verified);

    /**
     * Deletes up to {@code limit} challenges, oldest first, that expired, were verified or were
     * invalidated before the cutoff, or whose delivery failed and that were created before it.
     *
     * @return the number of challenges deleted by this invocation
     */
    int deleteTerminalBefore(Instant cutoff, int limit);
}
