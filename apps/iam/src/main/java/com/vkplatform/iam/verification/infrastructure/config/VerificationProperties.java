package com.vkplatform.iam.verification.infrastructure.config;

import com.vkplatform.iam.verification.domain.VerificationPolicy;
import com.vkplatform.iam.verification.domain.VerificationPolicy.Limit;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("iam.verification")
public record VerificationProperties(
        Duration codeTtl,
        int maxAttempts,
        Duration resendCooldown,
        int emailLimit,
        Duration emailWindow,
        int visitorLimit,
        Duration visitorWindow,
        int visitorDailyLimit,
        int totalDailyLimit
) {
    private static final Duration DAY = Duration.ofDays(1);

    VerificationPolicy toPolicy() {
        try {
            return new VerificationPolicy(
                    codeTtl,
                    maxAttempts,
                    resendCooldown,
                    new Limit(emailLimit, emailWindow),
                    new Limit(visitorLimit, visitorWindow),
                    new Limit(visitorDailyLimit, DAY),
                    new Limit(totalDailyLimit, DAY)
            );
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("IAM_VERIFICATION_* settings are invalid", exception);
        }
    }
}
