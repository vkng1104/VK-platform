package com.vkplatform.iam.verification.domain;

import com.vkplatform.iam.verification.domain.VerificationPolicy.Limit;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VerificationPolicyTest {
    private static final Limit LIMIT = new Limit(1, Duration.ofMinutes(1));

    @Test
    void rejectsRulesThatWouldDisableALimitOrEveryCode() {
        assertThatThrownBy(() -> new Limit(0, Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limit(1, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limit(1, Duration.ofNanos(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limit(1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy(Duration.ZERO, 5, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy(Duration.ofMinutes(5), 0, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy(Duration.ofMinutes(5), 5, Duration.ofMinutes(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static VerificationPolicy policy(Duration challengeTtl, int maxAttempts, Duration resendCooldown) {
        return new VerificationPolicy(challengeTtl, maxAttempts, resendCooldown, LIMIT, LIMIT, LIMIT, LIMIT);
    }
}
