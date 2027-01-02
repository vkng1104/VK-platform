package com.vkplatform.iam.session.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

public record OAuthClient(Profile profile, Instant issuedAt, String encodedSecret, Instant expiresAt) {
    /** Leaves room for the longest registration prefix, "service:", in the 128-character ID column. */
    public static final int MAX_CLIENT_ID_LENGTH = 120;

    public record Profile(
            String id, String clientId, String name, Set<String> methods, Set<String> grants,
            Set<String> redirects, Set<String> logoutRedirects, Set<String> scopes,
            Map<String, Object> clientSettings, Map<String, Object> tokenSettings
    ) {
        public Profile {
            methods = Set.copyOf(methods);
            grants = Set.copyOf(grants);
            redirects = Set.copyOf(redirects);
            logoutRedirects = Set.copyOf(logoutRedirects);
            scopes = Set.copyOf(scopes);
            clientSettings = Map.copyOf(clientSettings);
            tokenSettings = Map.copyOf(tokenSettings);
        }
    }

    @Override
    public String toString() {
        return "OAuthClient[" + profile.id() + "]";
    }
}
