package com.vkplatform.iam.session.infrastructure.config;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionPropertiesTest {
    private static final String SECRET = "trusted-bff-secret-with-32-characters";

    @Test
    void validatesEnabledExchangeConfiguration() {
        SessionProperties properties = properties(SECRET, URI.create("https://web.example.test"));

        assertThat(properties.enabled()).isTrue();
        assertThat(BffSessionOperation.values())
                .containsExactly(BffSessionOperation.EXCHANGE_AUTHENTICATION_GRANT);
    }

    @Test
    void rejectsWeakSecretsAndNonOriginUris() {
        assertThatThrownBy(() -> properties("é".repeat(37), URI.create("https://web.example.test")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("IAM_BFF_CLIENT_SECRET");
        assertThatThrownBy(() -> properties("short", URI.create("https://web.example.test")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IAM_BFF_CLIENT_SECRET");
        assertThatThrownBy(() -> properties(SECRET, URI.create("https://web.example.test/path")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IAM_BFF_ORIGIN");
        assertThatThrownBy(() -> new SessionProperties(
                true,
                "vk-platform-bff",
                SECRET,
                URI.create("https://web.example.test"),
                Duration.ofDays(30),
                " ",
                true
        )).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IAM_SESSION_COOKIE_NAME");
    }

    @Test
    void limitsTheClientIdToLeaveRoomForItsRegistrationPrefix() {
        assertThatCode(() -> withClientId("b".repeat(120))).doesNotThrowAnyException();
        assertThatThrownBy(() -> withClientId("b".repeat(121)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IAM_BFF_CLIENT_ID");
    }

    @Test
    void permitsEmptyValuesWhileTheFeatureIsDisabled() {
        SessionProperties properties = new SessionProperties(
                false, null, null, null, null, null, false
        );

        assertThat(properties.enabled()).isFalse();
    }

    private static SessionProperties properties(String secret, URI origin) {
        return properties("vk-platform-bff", secret, origin);
    }

    private static SessionProperties withClientId(String clientId) {
        return properties(clientId, SECRET, URI.create("https://web.example.test"));
    }

    private static SessionProperties properties(String clientId, String secret, URI origin) {
        return new SessionProperties(
                true,
                clientId,
                secret,
                origin,
                Duration.ofDays(30),
                "VK_IAM_SESSION",
                true
        );
    }
}
