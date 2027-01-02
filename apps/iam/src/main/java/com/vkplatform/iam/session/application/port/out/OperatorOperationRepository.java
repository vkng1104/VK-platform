package com.vkplatform.iam.session.application.port.out;

import java.time.Instant;
import java.util.Optional;

public interface OperatorOperationRepository {
    Optional<CompletedOperation> find(String operationId);

    void record(CompletedOperation operation);

    record CompletedOperation(
            String operationId, String operationType, String actorId, String targetId,
            String resultKeyId, Integer resultCount, Instant completedAt,
            byte[] requestFingerprint, Instant resultTimestamp
    ) {
        public CompletedOperation(
                String operationId, String operationType, String actorId, String targetId,
                String resultKeyId, Integer resultCount, Instant completedAt
        ) {
            this(operationId, operationType, actorId, targetId, resultKeyId, resultCount, completedAt, null, null);
        }

        public CompletedOperation {
            requestFingerprint = requestFingerprint == null ? null : requestFingerprint.clone();
        }

        @Override
        public byte[] requestFingerprint() {
            return requestFingerprint == null ? null : requestFingerprint.clone();
        }
    }
}
