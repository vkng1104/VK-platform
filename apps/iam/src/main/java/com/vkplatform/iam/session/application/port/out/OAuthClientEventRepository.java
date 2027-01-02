package com.vkplatform.iam.session.application.port.out;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.domain.OAuthClientEventType;

import java.time.Instant;
import java.util.UUID;

public interface OAuthClientEventRepository {
    void append(UUID id, String registeredClientId, OAuthClientEventType type, OperatorContext context, Instant occurredAt);
}
