package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.OAuthClientOperations;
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
import com.vkplatform.iam.session.domain.OAuthClientSecret;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.UnaryOperator;

public class OAuthClientCredentialService implements OAuthClientOperations {
    private static final short OPERATION_GUARD_ID = 1;
    private static final String ROTATE = "rotate-oauth-client-secret";

    private final OAuthClientOperationGuardRepository guard;
    private final OAuthClientRepository clients;
    private final OAuthClientEventRepository events;
    private final OperatorOperationRepository operations;
    private final UnaryOperator<String> encodeSecret;
    private final Clock clock;
    private final IamSecurityTelemetry telemetry;

    public OAuthClientCredentialService(
            OAuthClientOperationGuardRepository guard,
            OAuthClientRepository clients,
            OAuthClientEventRepository events,
            OperatorOperationRepository operations,
            UnaryOperator<String> encodeSecret,
            IamSecurityTelemetry telemetry,
            Clock clock
    ) {
        this.guard = Objects.requireNonNull(guard);
        this.clients = Objects.requireNonNull(clients);
        this.events = Objects.requireNonNull(events);
        this.operations = Objects.requireNonNull(operations);
        this.encodeSecret = Objects.requireNonNull(encodeSecret);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    @Transactional
    public OAuthClientSecretRotation rotateSecret(RotateOAuthClientSecret command) {
        long startedAt = telemetry.start();
        validate(command);
        String clientId = command.clientId().strip();
        Instant expiresAt = toDatabasePrecision(command.expiresAt());
        byte[] fingerprint = fingerprint(clientId, command.newSecret(), expiresAt);
        guard.lock(OPERATION_GUARD_ID);
        CompletedOperation previous = operations.find(
                command.operator().operationId()
        ).orElse(null);
        if (previous != null) {
            validateRetry(previous, command.operator(), clientId, fingerprint);
            telemetry.record(
                    IamSecurityTelemetry.Operation.OAUTH_CLIENT_SECRET_ROTATION,
                    IamSecurityTelemetry.Outcome.NOOP,
                    startedAt
            );
            return new OAuthClientSecretRotation(
                    clientId,
                    previous.completedAt(),
                    previous.resultTimestamp()
            );
        }
        Instant now = toDatabasePrecision(clock.instant());
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("OAuth client credential expiry must be in the future");
        }
        OAuthClient current = clients.lockActive(clientId)
                .orElseThrow(() -> new IllegalArgumentException("OAuth client was not found"));
        String id = current.profile().id();
        clients.changeSecret(id, encodeSecret.apply(command.newSecret()), expiresAt);
        events.append(UUID.randomUUID(), id, OAuthClientEventType.CREDENTIAL_ROTATED, command.operator(), now);
        operations.record(new CompletedOperation(
                command.operator().operationId(), ROTATE, command.operator().actorId(), clientId,
                null, null, now, fingerprint, expiresAt
        ));
        telemetry.recordAfterCommit(
                IamSecurityTelemetry.Operation.OAUTH_CLIENT_SECRET_ROTATION,
                IamSecurityTelemetry.Outcome.SUCCESS,
                startedAt
        );
        return new OAuthClientSecretRotation(clientId, now, expiresAt);
    }

    private static void validate(RotateOAuthClientSecret command) {
        Objects.requireNonNull(command);
        Objects.requireNonNull(command.operator());
        if (command.clientId() == null
                || !command.clientId().matches("[A-Za-z0-9._:-]{1,128}")
                || !OAuthClientSecret.valid(command.newSecret())) {
            throw new IllegalArgumentException("OAuth client credential rotation is invalid");
        }
    }

    private static void validateRetry(
            CompletedOperation previous,
            OperatorContext context,
            String clientId,
            byte[] fingerprint
    ) {
        if (!ROTATE.equals(previous.operationType())
                || !context.actorId().equals(previous.actorId())
                || !clientId.equals(previous.targetId())
                || !MessageDigest.isEqual(fingerprint, previous.requestFingerprint())) {
            throw new IllegalArgumentException("operator operation ID is already in use");
        }
    }

    private static byte[] fingerprint(String clientId, String secret, Instant expiresAt) {
        byte[] material = (clientId + "\0" + secret + "\0" + Objects.toString(expiresAt, ""))
                .getBytes(StandardCharsets.UTF_8);
        try {
            return MessageDigest.getInstance("SHA-256").digest(material);
        } catch (Exception exception) {
            throw new IllegalStateException("OAuth client operation cannot be fingerprinted", exception);
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    private static Instant toDatabasePrecision(Instant value) {
        return value == null ? null : value.truncatedTo(ChronoUnit.MICROS);
    }
}
