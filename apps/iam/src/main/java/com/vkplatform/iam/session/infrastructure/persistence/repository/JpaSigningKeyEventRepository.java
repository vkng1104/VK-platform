package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.application.port.out.SigningKeyEventRepository;
import com.vkplatform.iam.session.domain.SigningKeyEventType;
import com.vkplatform.iam.session.infrastructure.persistence.entity.SigningKeyEventEntity;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
class JpaSigningKeyEventRepository implements SigningKeyEventRepository {
    private final SpringDataSigningKeyEventRepository rows;

    JpaSigningKeyEventRepository(SpringDataSigningKeyEventRepository rows) {
        this.rows = rows;
    }

    @Override
    public void append(UUID id, String keyId, SigningKeyEventType type, OperatorContext context, Instant occurredAt) {
        rows.save(new SigningKeyEventEntity(id, keyId, type, context.actorId(), context.operationId(), occurredAt));
    }
}
