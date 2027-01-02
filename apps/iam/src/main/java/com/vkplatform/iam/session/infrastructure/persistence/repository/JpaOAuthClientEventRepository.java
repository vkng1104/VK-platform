package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.application.port.out.OAuthClientEventRepository;
import com.vkplatform.iam.session.domain.OAuthClientEventType;
import com.vkplatform.iam.session.infrastructure.persistence.entity.OAuthClientEventEntity;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
class JpaOAuthClientEventRepository implements OAuthClientEventRepository {
    private final SpringDataOAuthClientEventRepository rows;

    JpaOAuthClientEventRepository(SpringDataOAuthClientEventRepository rows) {
        this.rows = rows;
    }

    @Override
    public void append(UUID id, String registeredClientId, OAuthClientEventType type, OperatorContext context, Instant occurredAt) {
        rows.save(new OAuthClientEventEntity(id, registeredClientId, type, context.actorId(), context.operationId(), occurredAt));
    }
}
