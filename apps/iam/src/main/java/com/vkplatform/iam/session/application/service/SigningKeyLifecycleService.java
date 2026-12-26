package com.vkplatform.iam.session.application.service;

import com.vkplatform.iam.session.api.SigningKeyOperations;
import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.api.result.SigningKeySummary;
import com.vkplatform.iam.session.application.port.out.IamSecurityTelemetry;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyEventRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyFactory;
import com.vkplatform.iam.session.application.port.out.SigningKeyOperationGuardRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyProtector;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository;
import com.vkplatform.iam.session.application.port.out.SigningKeyRepository.KeyMetadata;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyEventType;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class SigningKeyLifecycleService implements SigningKeyOperations {
    private static final short OPERATION_GUARD_ID = 1;
    private static final String BOOTSTRAP = "bootstrap-signing-key";
    private static final String ROTATE = "rotate-signing-key";
    private static final String RETIRE = "retire-signing-keys";
    private static final String REENCRYPT = "reencrypt-signing-keys";
    private static final String COMPROMISE = "compromise-signing-key";

    private final SigningKeyOperationGuardRepository operationGuard;
    private final SigningKeyRepository keys;
    private final SigningKeyEventRepository events;
    private final OperatorOperationRepository completedOperations;
    private final SigningKeyProtector protector;
    private final SigningKeyFactory factory;
    private final Duration publicationWindow;
    private final IamSecurityTelemetry telemetry;
    private final Clock clock;

    public SigningKeyLifecycleService(
            SigningKeyOperationGuardRepository operationGuard,
            SigningKeyRepository keys,
            SigningKeyEventRepository events,
            OperatorOperationRepository completedOperations,
            SigningKeyProtector protector,
            SigningKeyFactory factory,
            Duration publicationWindow,
            IamSecurityTelemetry telemetry,
            Clock clock
    ) {
        this.operationGuard = Objects.requireNonNull(operationGuard);
        this.keys = Objects.requireNonNull(keys);
        this.events = Objects.requireNonNull(events);
        this.completedOperations = Objects.requireNonNull(completedOperations);
        this.protector = Objects.requireNonNull(protector);
        this.factory = Objects.requireNonNull(factory);
        this.publicationWindow = Objects.requireNonNull(publicationWindow);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    @Transactional
    public SigningKeySummary bootstrap(OperatorContext context) {
        Objects.requireNonNull(context);
        operationGuard.lock(OPERATION_GUARD_ID);
        CompletedOperation completed = findCompletedOperation(BOOTSTRAP, null, context);
        if (completed != null) {
            return storedKeyResult(completed);
        }
        Instant now = operationTime();
        SigningKey active = keys.lockByStatus(SigningKeyStatus.ACTIVE).orElse(null);
        if (active == null) {
            active = factory.bootstrap(now);
            activate(active, SigningKeyEventType.BOOTSTRAPPED, context, now);
        }
        recordCompletedOperation(BOOTSTRAP, null, active.id(), null, context, now);
        return summary(active);
    }

    @Override
    @Transactional
    public SigningKeySummary rotate(OperatorContext context) {
        Objects.requireNonNull(context);
        long startedAt = telemetry.start();
        operationGuard.lock(OPERATION_GUARD_ID);
        CompletedOperation completed = findCompletedOperation(ROTATE, null, context);
        if (completed != null) {
            telemetry.record(
                    IamSecurityTelemetry.Operation.SIGNING_KEY_ROTATION,
                    IamSecurityTelemetry.Outcome.NOOP,
                    startedAt
            );
            return storedKeyResult(completed);
        }
        Instant now = operationTime();
        SigningKey active = keys.lockByStatus(SigningKeyStatus.ACTIVE)
                .orElseThrow(() -> new IllegalStateException("active signing key is missing"));
        active.beginRetirement(now, now.plus(publicationWindow));
        keys.update(active);
        appendEvent(active.id(), SigningKeyEventType.ROTATION_STARTED, context, now);
        keys.flush();
        SigningKey next = factory.generate(now);
        activate(next, SigningKeyEventType.ACTIVATED, context, now);
        recordCompletedOperation(ROTATE, null, next.id(), null, context, now);
        telemetry.recordAfterCommit(
                IamSecurityTelemetry.Operation.SIGNING_KEY_ROTATION,
                IamSecurityTelemetry.Outcome.SUCCESS,
                startedAt
        );
        return summary(next);
    }

    @Override
    @Transactional
    public int retireExpired(OperatorContext context) {
        return retireExpired(context, false);
    }

    @Transactional
    public int pollExpired(OperatorContext context) {
        return retireExpired(context, true);
    }

    private int retireExpired(OperatorContext context, boolean scheduled) {
        Objects.requireNonNull(context);
        operationGuard.lock(OPERATION_GUARD_ID);
        CompletedOperation completed = findCompletedOperation(RETIRE, null, context);
        if (completed != null) {
            return storedCountResult(completed);
        }
        Instant now = operationTime();
        List<SigningKey> expired = keys.lockExpired(SigningKeyStatus.RETIRING, now);
        if (scheduled && expired.isEmpty()) {
            // The scheduler polls with a new operation ID each run, so a no-op is not recorded.
            return 0;
        }
        int retired = 0;
        for (SigningKey key : expired) {
            if (key.retire(now)) {
                keys.update(key);
                appendEvent(key.id(), SigningKeyEventType.RETIRED, context, now);
                retired++;
            }
        }
        recordCompletedOperation(RETIRE, null, null, retired, context, now);
        return retired;
    }

    @Override
    @Transactional
    public int reencrypt(int batchSize, OperatorContext context) {
        Objects.requireNonNull(context);
        if (batchSize < 1 || batchSize > 1_000) {
            throw new IllegalArgumentException("signing-key re-encryption batch size is invalid");
        }
        operationGuard.lock(OPERATION_GUARD_ID);
        String target = Integer.toString(batchSize);
        CompletedOperation completed = findCompletedOperation(REENCRYPT, target, context);
        if (completed != null) {
            return storedCountResult(completed);
        }
        List<SigningKey> batch = keys.lockNotProtectedBy(
                protector.currentProtectionKeyVersion(),
                batchSize
        );
        Instant now = operationTime();
        for (SigningKey key : batch) {
            reencryptKey(key, context, now);
        }
        recordCompletedOperation(REENCRYPT, target, null, batch.size(), context, now);
        return batch.size();
    }

    @Override
    @Transactional
    public SigningKeySummary compromise(String keyId, OperatorContext context) {
        Objects.requireNonNull(context);
        long startedAt = telemetry.start();
        String requiredKeyId = SigningKey.requireValidId(keyId);
        operationGuard.lock(OPERATION_GUARD_ID);
        CompletedOperation completed = findCompletedOperation(COMPROMISE, requiredKeyId, context);
        if (completed != null) {
            telemetry.record(
                    IamSecurityTelemetry.Operation.SIGNING_KEY_COMPROMISE,
                    IamSecurityTelemetry.Outcome.NOOP,
                    startedAt
            );
            return storedKeyResult(completed);
        }
        Instant now = operationTime();
        SigningKey compromised = keys.lockById(requiredKeyId)
                .orElseThrow(() -> new IllegalArgumentException("signing key was not found"));
        boolean replaceActive = compromised.status() == SigningKeyStatus.ACTIVE;
        if (compromised.compromise(now)) {
            keys.update(compromised);
            appendEvent(compromised.id(), SigningKeyEventType.COMPROMISED, context, now);
            if (replaceActive) {
                keys.flush();
                activate(factory.generate(now), SigningKeyEventType.ACTIVATED, context, now);
            }
        }
        recordCompletedOperation(COMPROMISE, requiredKeyId, compromised.id(), null, context, now);
        telemetry.recordAfterCommit(
                IamSecurityTelemetry.Operation.SIGNING_KEY_COMPROMISE,
                IamSecurityTelemetry.Outcome.SUCCESS,
                startedAt
        );
        return summary(compromised);
    }

    private void reencryptKey(SigningKey key, OperatorContext context, Instant now) {
        byte[] plaintext = protector.decrypt(
                key.id(),
                key.protectionKeyVersion(),
                key.encryptedPrivateKey(),
                key.encryptionNonce()
        );
        byte[] verified = null;
        try {
            SigningKeyProtector.EncryptedPrivateKey replacement = protector.encrypt(
                    key.id(),
                    plaintext
            );
            verified = protector.decrypt(
                    key.id(),
                    replacement.protectionKeyVersion(),
                    replacement.ciphertext(),
                    replacement.nonce()
            );
            if (!MessageDigest.isEqual(plaintext, verified)) {
                throw new IllegalStateException("signing-key re-encryption verification failed");
            }
            key.replaceProtection(
                    replacement.protectionKeyVersion(),
                    replacement.ciphertext(),
                    replacement.nonce()
            );
            keys.update(key);
            appendEvent(key.id(), SigningKeyEventType.REENCRYPTED, context, now);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
            if (verified != null) {
                Arrays.fill(verified, (byte) 0);
            }
        }
    }

    private Instant operationTime() {
        // Match PostgreSQL timestamptz precision so the first response equals every replay.
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private void activate(SigningKey key, SigningKeyEventType event, OperatorContext context, Instant now) {
        keys.insert(key);
        appendEvent(key.id(), event, context, now);
    }

    private void appendEvent(
            String keyId,
            SigningKeyEventType eventType,
            OperatorContext context,
            Instant now
    ) {
        events.append(UUID.randomUUID(), keyId, eventType, context, now);
    }

    /**
     * Idempotency check: the operation ID is the idempotency key. Returns the earlier run's record so
     * the caller can return its result instead of repeating the work, or null on the first run.
     * Reusing an ID for a different operation, actor, or target is rejected.
     */
    private CompletedOperation findCompletedOperation(
            String type,
            String target,
            OperatorContext context
    ) {
        CompletedOperation existing = completedOperations.find(context.operationId()).orElse(null);
        if (existing == null) {
            return null;
        }
        if (!type.equals(existing.operationType())
                || !context.actorId().equals(existing.actorId())
                || !Objects.equals(target, existing.targetId())) {
            throw new IllegalArgumentException("operator operation ID is already in use");
        }
        return existing;
    }

    /** Saved in the same transaction as the key change, so neither can exist without the other. */
    private void recordCompletedOperation(
            String type,
            String target,
            String resultKeyId,
            Integer resultCount,
            OperatorContext context,
            Instant now
    ) {
        completedOperations.record(new CompletedOperation(
                context.operationId(),
                type,
                context.actorId(),
                target,
                resultKeyId,
                resultCount,
                now
        ));
    }

    private SigningKeySummary storedKeyResult(CompletedOperation operation) {
        if (operation.resultKeyId() == null) {
            throw new IllegalStateException("stored operator result is invalid");
        }
        KeyMetadata key = keys.findMetadataById(operation.resultKeyId())
                .orElseThrow(() -> new IllegalStateException("stored operator result key is missing"));
        // Bootstrap and rotation returned an active key, even if it has since retired.
        // Compromise returns a terminal state, including a previously retired key.
        return switch (operation.operationType()) {
            case BOOTSTRAP, ROTATE -> new SigningKeySummary(
                    key.id(), key.algorithm(), SigningKeyStatus.ACTIVE.name(), key.activatedAt(),
                    null, null, null
            );
            case COMPROMISE -> new SigningKeySummary(
                    key.id(), key.algorithm(), key.status().name(), key.activatedAt(),
                    key.publishUntil(), key.retiredAt(), key.compromisedAt()
            );
            default -> throw new IllegalStateException("stored operator result is invalid");
        };
    }

    private static int storedCountResult(CompletedOperation operation) {
        if (operation.resultCount() == null) {
            throw new IllegalStateException("stored operator result is invalid");
        }
        return operation.resultCount();
    }

    private static SigningKeySummary summary(SigningKey key) {
        return new SigningKeySummary(
                key.id(),
                key.algorithm(),
                key.status().name(),
                key.activatedAt(),
                key.publishUntil(),
                key.retiredAt(),
                key.compromisedAt()
        );
    }
}
