package com.vkplatform.iam.session.domain;

import java.time.Duration;

public record SessionPolicy(
        String bffClientId,
        Duration absoluteTtl
) {
    public SessionPolicy {
        if (bffClientId == null || bffClientId.isBlank() || bffClientId.length() > OAuthClient.MAX_CLIENT_ID_LENGTH
                || !bffClientId.equals(bffClientId.strip())) {
            throw new IllegalStateException("IAM_BFF_CLIENT_ID is invalid or longer than "
                    + OAuthClient.MAX_CLIENT_ID_LENGTH + " characters");
        }
        if (absoluteTtl == null || absoluteTtl.isZero() || absoluteTtl.isNegative()) {
            throw new IllegalStateException("IAM_ABSOLUTE_SESSION_TTL must be greater than zero");
        }
    }
}
