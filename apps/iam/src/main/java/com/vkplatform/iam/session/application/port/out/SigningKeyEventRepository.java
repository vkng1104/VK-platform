package com.vkplatform.iam.session.application.port.out;

import com.vkplatform.iam.session.api.command.OperatorContext;
import com.vkplatform.iam.session.domain.SigningKeyEventType;

import java.time.Instant;
import java.util.UUID;

public interface SigningKeyEventRepository {
    void append(UUID id, String keyId, SigningKeyEventType type, OperatorContext context, Instant occurredAt);
}
