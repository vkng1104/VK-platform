package com.vkplatform.iam.session.web;

import java.util.Objects;
import java.util.UUID;

/**
 * The account and session behind the verified access token of the current request.
 * Declare it as a controller method parameter; {@link CurrentSessionArgumentResolver} fills it.
 */
public record CurrentSession(UUID accountId, UUID sessionId) {
    public CurrentSession {
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(sessionId);
    }
}
