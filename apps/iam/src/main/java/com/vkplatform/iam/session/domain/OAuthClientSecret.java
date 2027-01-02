package com.vkplatform.iam.session.domain;

import java.nio.charset.StandardCharsets;

public final class OAuthClientSecret {
    private OAuthClientSecret() {
    }

    public static boolean valid(String secret) {
        if (secret == null || secret.isBlank() || secret.length() > 72) {
            return false;
        }
        int bytes = secret.getBytes(StandardCharsets.UTF_8).length;
        return bytes >= 32 && bytes <= 72;
    }
}
