package com.vkplatform.iam.session.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OAuthClientSecretTest {
    @Test
    void enforcesBcryptLimitsInUtf8Bytes() {
        assertThat(OAuthClientSecret.valid(null)).isFalse();
        assertThat(OAuthClientSecret.valid(" ".repeat(32))).isFalse();
        assertThat(OAuthClientSecret.valid("a".repeat(31))).isFalse();
        assertThat(OAuthClientSecret.valid("a".repeat(32))).isTrue();
        assertThat(OAuthClientSecret.valid("a".repeat(72))).isTrue();
        assertThat(OAuthClientSecret.valid("a".repeat(73))).isFalse();
        assertThat(OAuthClientSecret.valid("é".repeat(36))).isTrue();
        assertThat(OAuthClientSecret.valid("é".repeat(36) + "a")).isFalse();
    }
}
