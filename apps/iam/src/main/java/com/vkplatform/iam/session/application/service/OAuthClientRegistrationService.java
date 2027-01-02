package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.OAuthClientReadiness;
import com.vkplatform.iam.session.api.OAuthClientRegistrationOperations;
import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.application.port.out.OAuthClientEventRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.OAuthClientRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import com.vkplatform.iam.session.domain.OAuthClient;
import com.vkplatform.iam.session.domain.OAuthClientEventType;
import com.vkplatform.iam.session.domain.OAuthClientSecret;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.UnaryOperator;

public class OAuthClientRegistrationService implements OAuthClientRegistrationOperations, OAuthClientReadiness {
    private static final Logger LOGGER = LoggerFactory.getLogger(OAuthClientRegistrationService.class);
    private static final String RECONCILE = "reconcile-oauth-clients";

    public record DesiredClient(String prefix, OAuthClient.Profile profile, String bootstrapSecret) {
        @Override
        public String toString() {
            return "DesiredClient[" + profile.id() + "]";
        }
    }

    private final OAuthClientOperationGuardRepository guard;
    private final OAuthClientRepository clients;
    private final OAuthClientEventRepository events;
    private final OperatorOperationRepository operations;
    private final UnaryOperator<String> encodeSecret;
    private final List<DesiredClient> desired;
    private final Clock clock;

    public OAuthClientRegistrationService(
            OAuthClientOperationGuardRepository guard,
            OAuthClientRepository clients,
            OAuthClientEventRepository events,
            OperatorOperationRepository operations,
            UnaryOperator<String> encodeSecret,
            DesiredClient bff,
            DesiredClient service,
            Clock clock
    ) {
        this.guard = Objects.requireNonNull(guard);
        this.clients = Objects.requireNonNull(clients);
        this.events = Objects.requireNonNull(events);
        this.operations = Objects.requireNonNull(operations);
        this.encodeSecret = Objects.requireNonNull(encodeSecret);
        this.desired = List.of(bff, service);
        this.clock = Objects.requireNonNull(clock);
        if (bff.profile().clientId().equals(service.profile().clientId())) {
            throw new IllegalStateException("IAM_BFF_CLIENT_ID and IAM_SERVICE_CLIENT_ID must differ");
        }
    }

    @Override
    @Transactional
    public int reconcile(OperatorContext context) {
        Objects.requireNonNull(context);
        guard.lock((short) 1);
        CompletedOperation previous = operations.find(context.operationId()).orElse(null);
        if (previous != null) {
            if (!RECONCILE.equals(previous.operationType())
                    || !context.actorId().equals(previous.actorId()) || previous.targetId() != null) {
                throw new IllegalArgumentException("operator operation ID is already in use");
            }
            if (previous.resultCount() == null) {
                throw new IllegalStateException("stored operator result is invalid");
            }
            return previous.resultCount();
        }

        Instant now = clock.instant();
        List<String> disabled = new ArrayList<>();
        // Release old client IDs before registering either replacement.
        for (DesiredClient client : desired) {
            List<String> obsolete = obsoleteIds(client);
            while (!obsolete.isEmpty()) {
                for (String id : obsolete) {
                    clients.disable(id, now);
                    events.append(UUID.randomUUID(), id, OAuthClientEventType.DISABLED, context, now);
                    disabled.add(id);
                }
                obsolete = obsoleteIds(client);
            }
        }
        int changed = disabled.size();
        for (DesiredClient client : desired) {
            changed += reconcileClient(client, context, now);
        }
        operations.record(new CompletedOperation(
                context.operationId(), RECONCILE, context.actorId(), null, null, changed, now
        ));
        if (!disabled.isEmpty()) {
            // An unexpected ID here usually means a wrong client ID in the configuration.
            LOGGER.warn("OAuth client reconciliation disabled registrations and cleared their secrets: {}", disabled);
        }
        return changed;
    }

    private List<String> obsoleteIds(DesiredClient client) {
        return clients.otherActiveIds(client.prefix(), client.profile().id());
    }

    private int reconcileClient(DesiredClient desired, OperatorContext context, Instant now) {
        OAuthClient.Profile profile = desired.profile();
        OAuthClient current = clients.lockActive(profile.clientId()).orElse(null);
        if (current != null && !profile.id().equals(current.profile().id())) {
            throw new IllegalStateException("OAuth client internal ID is incompatible");
        }
        String encoded = current == null ? null : current.encodedSecret();
        if (encoded == null || encoded.isBlank()) {
            if (!OAuthClientSecret.valid(desired.bootstrapSecret())) {
                throw new IllegalStateException("OAuth bootstrap secret for " + profile.clientId()
                        + " must contain 32 to 72 UTF-8 bytes");
            }
            encoded = encodeSecret.apply(desired.bootstrapSecret());
        } else if (profile.equals(current.profile())) {
            return 0;
        }
        clients.register(new OAuthClient(profile, current == null ? now : current.issuedAt(),
                encoded, current == null ? null : current.expiresAt()));
        events.append(UUID.randomUUID(), profile.id(),
                current == null ? OAuthClientEventType.REGISTERED : OAuthClientEventType.RECONCILED,
                context, now);
        return 1;
    }

    @Override
    @Transactional(readOnly = true)
    public Readiness readiness() {
        try {
            Instant now = clock.instant();
            for (DesiredClient configured : desired) {
                String id = configured.profile().clientId();
                OAuthClient client = clients.findActive(id).orElse(null);
                if (client == null) {
                    return new Readiness(false, "required_oauth_client_missing", id);
                }
                if (!configured.profile().equals(client.profile()) || !obsoleteIds(configured).isEmpty()) {
                    return new Readiness(false, "oauth_client_configuration_drift", id);
                }
                if (client.encodedSecret() == null || client.encodedSecret().isBlank()) {
                    return new Readiness(false, "oauth_client_secret_missing", id);
                }
                if (client.expiresAt() != null && !client.expiresAt().isAfter(now)) {
                    return new Readiness(false, "oauth_client_secret_expired", id);
                }
            }
            return new Readiness(true, null);
        } catch (RuntimeException exception) {
            return new Readiness(false, "oauth_client_state_unavailable");
        }
    }
}
