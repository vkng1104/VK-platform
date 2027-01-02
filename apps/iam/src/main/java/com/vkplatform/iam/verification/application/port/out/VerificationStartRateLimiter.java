package com.vkplatform.iam.verification.application.port.out;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

public interface VerificationStartRateLimiter {
    /**
     * Checks every limit on requesting a code and, only if all of them allow it, counts this start.
     * A counted start stays counted, even if sending the code fails later.
     *
     * @param requesterFingerprint the visitor, or null when unknown, which skips the visitor limits
     * @return how long to wait until every limit allows a start, or empty when this one is allowed
     * @throws com.vkplatform.iam.verification.domain.VerificationFailure when the limits cannot be
     *         checked. The caller must not send a code then.
     */
    Optional<Duration> acquire(UUID startId, byte[] emailFingerprint, byte[] requesterFingerprint);
}
