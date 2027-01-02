package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.api.command.RotateOAuthClientSecret;
import com.vkplatform.iam.session.api.result.OAuthClientSecretRotation;
import com.vkplatform.iam.session.application.port.out.IamSecurityTelemetry;
import com.vkplatform.iam.session.application.port.out.OAuthClientEventRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import com.vkplatform.iam.session.domain.OAuthClient;
import com.vkplatform.iam.session.domain.OAuthClientEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OAuthClientCredentialServiceTest {
    // PostgreSQL keeps microseconds, so results must drop the remaining nanoseconds.
    private static final Instant NOW = Instant.parse("2026-10-30T04:00:00.123456Z");
    private static final Instant EXPIRES_AT = NOW.plusSeconds(3600);
    private static final OperatorContext OPERATOR = new OperatorContext("operator", "rotate");
    private static final String SECRET = "n".repeat(32);

    private final OAuthClientOperationGuardRepository guard = mock(OAuthClientOperationGuardRepository.class);
    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final OAuthClientEventRepository events = mock(OAuthClientEventRepository.class);
    private final OperatorOperationRepository operations = mock(OperatorOperationRepository.class);
    private final IamSecurityTelemetry telemetry = mock(IamSecurityTelemetry.class);
    private final OAuthClientCredentialService service = new OAuthClientCredentialService(
            guard, clients, events, operations, raw -> "encoded:" + raw, telemetry,
            Clock.fixed(NOW.plusNanos(789), ZoneOffset.UTC)
    );

    @Test
    void rejectsUnsupportedSecretsBeforeTakingLocks() {
        assertThatThrownBy(() -> service.rotateSecret(command("api", "s".repeat(73), null, OPERATOR)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(guard, clients, events, operations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "has space", "has,comma"})
    void rejectsInvalidClientIdsBeforeTakingLocks(String clientId) {
        assertThatThrownBy(() -> service.rotateSecret(command(clientId, SECRET, null, OPERATOR)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(guard, clients, events, operations);
    }

    @Test
    void replacesTheSecretAndRecordsTheOperationUnderTheGuard() {
        storeClient();

        assertThat(service.rotateSecret(command("api", SECRET, EXPIRES_AT.plusNanos(789), OPERATOR)))
                .isEqualTo(new OAuthClientSecretRotation("api", NOW, EXPIRES_AT));

        var order = inOrder(guard, operations, clients);
        order.verify(guard).lock((short) 1);
        order.verify(operations).find("rotate");
        order.verify(clients).lockActive("api");
        order.verify(clients).changeSecret("service:api", "encoded:" + SECRET, EXPIRES_AT);
        verify(events).append(
                any(), eq("service:api"), eq(OAuthClientEventType.CREDENTIAL_ROTATED), eq(OPERATOR), eq(NOW));
        CompletedOperation recorded = recordedOperation();
        assertThat(recorded.targetId()).isEqualTo("api");
        assertThat(recorded.resultTimestamp()).isEqualTo(EXPIRES_AT);
        assertThat(recorded.requestFingerprint()).hasSize(32);
    }

    @Test
    void returnsTheRecordedResultOnRetryEvenAfterTheExpiryPassed() {
        storeClient();
        var command = command("api", SECRET, EXPIRES_AT, OPERATOR);
        var first = service.rotateSecret(command);
        var recorded = recordedOperation();
        when(operations.find("rotate")).thenReturn(Optional.of(recorded));
        var later = new OAuthClientCredentialService(
                guard, clients, events, operations,
                raw -> { throw new AssertionError("unexpected encoding"); }, telemetry,
                Clock.fixed(EXPIRES_AT.plusSeconds(1), ZoneOffset.UTC)
        );

        assertThat(later.rotateSecret(command)).isEqualTo(first);
        verify(clients).changeSecret(any(), any(), any());
        verify(operations).record(any());
        verify(telemetry).recordAfterCommit(
                IamSecurityTelemetry.Operation.OAUTH_CLIENT_SECRET_ROTATION, IamSecurityTelemetry.Outcome.SUCCESS, 0
        );
        verify(telemetry).record(
                IamSecurityTelemetry.Operation.OAUTH_CLIENT_SECRET_ROTATION, IamSecurityTelemetry.Outcome.NOOP, 0
        );
    }

    @Test
    void rejectsAnOperationIdReusedWithDifferentInput() {
        storeClient();
        service.rotateSecret(command("api", SECRET, EXPIRES_AT, OPERATOR));
        var recorded = recordedOperation();
        when(operations.find("rotate")).thenReturn(Optional.of(recorded));

        for (var changed : new RotateOAuthClientSecret[]{
                command("other", SECRET, EXPIRES_AT, OPERATOR),
                command("api", "x".repeat(32), EXPIRES_AT, OPERATOR),
                command("api", SECRET, null, OPERATOR),
                command("api", SECRET, EXPIRES_AT, new OperatorContext("someone-else", "rotate"))
        }) {
            assertThatThrownBy(() -> service.rotateSecret(changed))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already in use");
        }
    }

    @Test
    void rejectsAnExpiryThatIsNotInTheFuture() {
        storeClient();

        assertThatThrownBy(() -> service.rotateSecret(command("api", SECRET, NOW, OPERATOR)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("future");
        verifyNothingChanged();
    }

    @Test
    void rejectsAClientThatIsNotActive() {
        assertThatThrownBy(() -> service.rotateSecret(command("api", SECRET, null, OPERATOR)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not found");
        verifyNothingChanged();
    }

    private void storeClient() {
        var profile = new OAuthClient.Profile("service:api", "api", "Service", Set.of("client_secret_basic"),
                Set.of("client_credentials"), Set.of(), Set.of(), Set.of("scope"), Map.of(), Map.of());
        when(clients.lockActive("api"))
                .thenReturn(Optional.of(new OAuthClient(profile, NOW.minusSeconds(60), "old-hash", null)));
    }

    private CompletedOperation recordedOperation() {
        var recorded = ArgumentCaptor.forClass(CompletedOperation.class);
        verify(operations).record(recorded.capture());
        return recorded.getValue();
    }

    private void verifyNothingChanged() {
        verify(clients, never()).changeSecret(any(), any(), any());
        verifyNoInteractions(events);
        verify(operations, never()).record(any());
    }

    private static RotateOAuthClientSecret command(
            String clientId, String secret, Instant expiresAt, OperatorContext operator
    ) {
        return new RotateOAuthClientSecret(clientId, secret, expiresAt, operator);
    }
}
