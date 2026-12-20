package com.vkplatform.iam.session.infrastructure.persistence.entity;

import com.vkplatform.iam.platform.persistence.AbstractAssignedIdEntity;
import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository.CompletedOperation;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "operator_operations", schema = "iam_session")
public class OperatorOperationEntity extends AbstractAssignedIdEntity<String> {
    @Id
    @Column(name = "operation_id", length = 128)
    private String operationId;

    @Column(name = "operation_type", nullable = false, length = 64)
    private String operationType;

    @Column(name = "actor_id", nullable = false, length = 128)
    private String actorId;

    @Column(name = "target_id", length = 128)
    private String targetId;

    @Column(name = "result_key_id", length = 128)
    private String resultKeyId;

    @Column(name = "result_count")
    private Integer resultCount;

    @Column(name = "request_fingerprint")
    private byte[] requestFingerprint;

    @Column(name = "result_timestamp")
    private Instant resultTimestamp;

    @Column(name = "completed_at", nullable = false)
    private Instant completedAt;

    protected OperatorOperationEntity() {
    }

    public OperatorOperationEntity(CompletedOperation operation) {
        this(
                operation.operationId(),
                operation.operationType(),
                operation.actorId(),
                operation.targetId(),
                operation.resultKeyId(),
                operation.resultCount(),
                null,
                null,
                operation.completedAt()
        );
    }

    public OperatorOperationEntity(
            String operationId,
            String operationType,
            String actorId,
            String targetId,
            String resultKeyId,
            Integer resultCount,
            byte[] requestFingerprint,
            Instant resultTimestamp,
            Instant completedAt
    ) {
        this.operationId = operationId;
        this.operationType = operationType;
        this.actorId = actorId;
        this.targetId = targetId;
        this.resultKeyId = resultKeyId;
        this.resultCount = resultCount;
        this.requestFingerprint = requestFingerprint == null ? null : requestFingerprint.clone();
        this.resultTimestamp = resultTimestamp;
        this.completedAt = completedAt;
    }

    @Override
    public String getId() {
        return operationId;
    }

    public CompletedOperation toDomain() {
        return new CompletedOperation(
                operationId, operationType, actorId, targetId, resultKeyId, resultCount, completedAt
        );
    }

    public String operationType() {
        return operationType;
    }

    public String actorId() {
        return actorId;
    }

    public String targetId() {
        return targetId;
    }

    public Integer resultCount() {
        return resultCount;
    }

    public byte[] requestFingerprint() {
        return requestFingerprint == null ? null : requestFingerprint.clone();
    }

    public Instant resultTimestamp() {
        return resultTimestamp;
    }

    public Instant completedAt() {
        return completedAt;
    }
}
