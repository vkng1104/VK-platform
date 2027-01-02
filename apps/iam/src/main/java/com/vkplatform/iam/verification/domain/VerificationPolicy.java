package com.vkplatform.iam.verification.domain;

import java.time.Duration;
import java.util.Objects;

/**
 * The rules for emailed codes. A visitor and the whole service each have a limit over a longer
 * window too, so that staying just under a short limit does not add up to a flood.
 */
public record VerificationPolicy(
        Duration challengeTtl,
        int maxAttempts,
        Duration resendCooldown,
        Limit emailLimit,
        Limit visitorLimit,
        Limit visitorDailyLimit,
        Limit totalLimit
) {
    public VerificationPolicy {
        requirePositive(challengeTtl);
        requirePositive(resendCooldown);
        if (maxAttempts < 1 || maxAttempts > Short.MAX_VALUE) {
            throw new IllegalArgumentException("verification attempts are out of range");
        }
        Objects.requireNonNull(emailLimit);
        Objects.requireNonNull(visitorLimit);
        Objects.requireNonNull(visitorDailyLimit);
        Objects.requireNonNull(totalLimit);
    }

    /** At most this many starts in any window of this length. */
    public record Limit(int starts, Duration window) {
        public Limit {
            if (starts < 1) {
                throw new IllegalArgumentException("a verification limit must allow at least one start");
            }
            requirePositive(window);
        }
    }

    private static void requirePositive(Duration value) {
        // Redis counts in milliseconds, so anything shorter would be no limit at all.
        if (value == null || value.toMillis() < 1) {
            throw new IllegalArgumentException("verification durations must be at least a millisecond");
        }
    }
}
