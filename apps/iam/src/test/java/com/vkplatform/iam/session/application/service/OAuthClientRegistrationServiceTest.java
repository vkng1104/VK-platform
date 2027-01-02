package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.OAuthClientReadiness.Readiness;
import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.application.port.out.OAuthClientEventRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import com.vkplatform.iam.session.application.service.OAuthClientRegistrationService.DesiredClient;
import com.vkplatform.iam.session.domain.OAuthClient;
import com.vkplatform.iam.session.domain.OAuthClientEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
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

class OAuthClientRegistrationServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-30T04:00:00Z");
    private static final Instant ISSUED_AT = NOW.minusSeconds(3600);
    private static final Instant EXPIRES_AT = NOW.plusSeconds(3600);
    private static final OperatorContext CONTEXT = new OperatorContext("operator", "op");
    private static final OAuthClient.Profile BFF = profile("bff:web", "web", "BFF");
    private static final OAuthClient.Profile SERVICE = profile("service:api", "api", "Service");
    private static final String BFF_SECRET = "b".repeat(32);
    private static final String SERVICE_SECRET = "s".repeat(32);

    private final OAuthClientOperationGuardRepository guard = mock(OAuthClientOperationGuardRepository.class);
    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final OAuthClientEventRepository events = mock(OAuthClientEventRepository.class);
    private final OperatorOperationRepository operations = mock(OperatorOperationRepository.class);
    private final OAuthClientRegistrationService service = service(BFF_SECRET, SERVICE_SECRET);

    @Test
    void rejectsTheSameClientIdForBothClients() {
        assertThatThrownBy(() -> new OAuthClientRegistrationService(
                guard, clients, events, operations, raw -> raw,
                new DesiredClient("bff:", profile("bff:same", "same", "BFF"), BFF_SECRET),
                new DesiredClient("service:", profile("service:same", "same", "Service"), SERVICE_SECRET),
                Clock.systemUTC()
        )).isInstanceOf(IllegalStateException.class).hasMessageContaining("must differ");
    }

    @Test
    void registersMissingClientsWithEncodedBootstrapSecretsUnderTheGuard() {
        assertThat(service.reconcile(CONTEXT)).isEqualTo(2);

        var order = inOrder(guard, operations, clients);
        order.verify(guard).lock((short) 1);
        order.verify(operations).find("op");
        order.verify(clients).register(new OAuthClient(BFF, NOW, "encoded:" + BFF_SECRET, null));
        order.verify(clients).register(new OAuthClient(SERVICE, NOW, "encoded:" + SERVICE_SECRET, null));
        order.verify(operations).record(completed("reconcile-oauth-clients", "operator", null, 2));
        verifyEvent(BFF.id(), OAuthClientEventType.REGISTERED);
        verifyEvent(SERVICE.id(), OAuthClientEventType.REGISTERED);
    }

    @Test
    void recordsZeroChangesWhenClientsAlreadyMatch() {
        store(BFF, "bff-hash", null);
        store(SERVICE, "service-hash", EXPIRES_AT);

        assertThat(service.reconcile(CONTEXT)).isZero();

        verify(clients, never()).register(any());
        verifyNoInteractions(events);
        verify(operations).record(completed("reconcile-oauth-clients", "operator", null, 0));
    }

    @Test
    void repairsDriftWithoutReplacingTheSecretIssueTimeOrExpiry() {
        store(BFF, "bff-hash", null);
        store(profile(SERVICE.id(), SERVICE.clientId(), "Drifted"), "rotated-hash", EXPIRES_AT);

        assertThat(service.reconcile(CONTEXT)).isOne();

        verify(clients).register(new OAuthClient(SERVICE, ISSUED_AT, "rotated-hash", EXPIRES_AT));
        verifyEvent(SERVICE.id(), OAuthClientEventType.RECONCILED);
    }

    @Test
    void rejectsAnUnsupportedBootstrapSecretOnlyWhenItIsNeeded() {
        store(BFF, "bff-hash", null);
        var withoutServiceSecret = service(BFF_SECRET, "");

        assertThatThrownBy(() -> withoutServiceSecret.reconcile(CONTEXT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bootstrap secret for api");
        verify(operations, never()).record(any());

        store(SERVICE, "service-hash", null);
        assertThat(withoutServiceSecret.reconcile(CONTEXT)).isZero();
    }

    @Test
    void rejectsAnActiveClientWithAnotherInternalId() {
        store(profile("custom:web", "web", "Custom"), "hash", null);

        assertThatThrownBy(() -> service.reconcile(CONTEXT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("internal ID");
        verify(clients, never()).register(any());
        verify(operations, never()).record(any());
    }

    @Test
    void disablesEveryBatchOfObsoleteClientsBeforeRegisteringReplacements() {
        when(clients.otherActiveIds("bff:", BFF.id()))
                .thenReturn(List.of("bff:old-1", "bff:api")).thenReturn(List.of("bff:old-2")).thenReturn(List.of());
        when(clients.otherActiveIds("service:", SERVICE.id()))
                .thenReturn(List.of("service:web")).thenReturn(List.of());

        assertThat(service.reconcile(CONTEXT)).isEqualTo(6);

        var order = inOrder(clients);
        for (String id : List.of("bff:old-1", "bff:api", "bff:old-2", "service:web")) {
            order.verify(clients).disable(id, NOW);
            verifyEvent(id, OAuthClientEventType.DISABLED);
        }
        order.verify(clients).register(new OAuthClient(BFF, NOW, "encoded:" + BFF_SECRET, null));
        order.verify(clients).register(new OAuthClient(SERVICE, NOW, "encoded:" + SERVICE_SECRET, null));
    }

    @Test
    void returnsTheRecordedCountOnRetryWithoutTouchingClients() {
        when(operations.find("op"))
                .thenReturn(Optional.of(completed("reconcile-oauth-clients", "operator", null, 2)));

        assertThat(service.reconcile(CONTEXT)).isEqualTo(2);

        verifyNoInteractions(clients, events);
        verify(operations, never()).record(any());
    }

    @ParameterizedTest
    @CsvSource({
            "rotate-oauth-client-secret, operator,",
            "reconcile-oauth-clients, someone-else,",
            "reconcile-oauth-clients, operator, web"
    })
    void rejectsAnOperationIdUsedByAnotherCommand(String type, String actor, String target) {
        when(operations.find("op")).thenReturn(Optional.of(completed(type, actor, target, 2)));

        assertThatThrownBy(() -> service.reconcile(CONTEXT))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already in use");
        verifyNoInteractions(clients, events);
    }

    @Test
    void rejectsARecordedOperationWithoutItsCount() {
        when(operations.find("op"))
                .thenReturn(Optional.of(completed("reconcile-oauth-clients", "operator", null, null)));

        assertThatThrownBy(() -> service.reconcile(CONTEXT)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsTheReasonAndClientWhenNotReady() {
        store(BFF, "bff-hash", null);
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "required_oauth_client_missing", "api"));

        store(profile(SERVICE.id(), SERVICE.clientId(), "Drifted"), "hash", null);
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "oauth_client_configuration_drift", "api"));

        store(SERVICE, null, null);
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "oauth_client_secret_missing", "api"));

        store(SERVICE, "hash", NOW);
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "oauth_client_secret_expired", "api"));

        store(SERVICE, "hash", NOW.plusNanos(1));
        assertThat(service.readiness()).isEqualTo(new Readiness(true, null));

        when(clients.otherActiveIds("service:", SERVICE.id())).thenReturn(List.of("service:old"));
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "oauth_client_configuration_drift", "api"));

        when(clients.findActive("web")).thenThrow(new IllegalStateException("database unavailable"));
        assertThat(service.readiness()).isEqualTo(new Readiness(false, "oauth_client_state_unavailable"));
    }

    private OAuthClientRegistrationService service(String bffSecret, String serviceSecret) {
        return new OAuthClientRegistrationService(
                guard, clients, events, operations, raw -> "encoded:" + raw,
                new DesiredClient("bff:", BFF, bffSecret),
                new DesiredClient("service:", SERVICE, serviceSecret),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private void store(OAuthClient.Profile profile, String secret, Instant expiresAt) {
        var client = Optional.of(new OAuthClient(profile, ISSUED_AT, secret, expiresAt));
        when(clients.findActive(profile.clientId())).thenReturn(client);
        when(clients.lockActive(profile.clientId())).thenReturn(client);
    }

    private void verifyEvent(String id, OAuthClientEventType type) {
        verify(events).append(any(), eq(id), eq(type), eq(CONTEXT), eq(NOW));
    }

    private static CompletedOperation completed(String type, String actor, String target, Integer count) {
        return new CompletedOperation("op", type, actor, target, null, count, NOW);
    }

    private static OAuthClient.Profile profile(String id, String clientId, String name) {
        return new OAuthClient.Profile(id, clientId, name, Set.of("client_secret_basic"), Set.of("grant"),
                Set.of(), Set.of(), Set.of("scope"), Map.of(), Map.of());
    }
}
