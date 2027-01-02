package com.vkplatform.iam.verification.application.service;

import com.vkplatform.iam.verification.application.port.out.EmailVerificationChallengeRepository;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * Deletes terminal challenges once they are older than the retention. Each run deletes one
 * bounded batch and skips rows that another transaction is using.
 */
public final class EmailVerificationCleanupService {
    private final EmailVerificationChallengeRepository challenges;
    private final Clock clock;
    private final Duration retention;
    private final int batchSize;

    public EmailVerificationCleanupService(
            EmailVerificationChallengeRepository challenges,
            Clock clock,
            Duration retention,
            int batchSize
    ) {
        this.challenges = Objects.requireNonNull(challenges);
        this.clock = Objects.requireNonNull(clock);
        this.retention = requirePositive(retention, "email verification retention");
        if (batchSize <= 0) {
            throw new IllegalArgumentException("email verification cleanup batch size must be positive");
        }
        this.batchSize = batchSize;
    }

    public int cleanupOnce() {
        return challenges.deleteTerminalBefore(clock.instant().minus(retention), batchSize);
    }

    private static Duration requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
