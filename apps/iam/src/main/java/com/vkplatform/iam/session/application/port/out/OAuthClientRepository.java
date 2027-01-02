package com.vkplatform.iam.session.application.port.out;

import com.vkplatform.iam.session.domain.OAuthClient;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface OAuthClientRepository {
    Optional<OAuthClient> findActive(String clientId);

    Optional<OAuthClient> lockActive(String clientId);

    List<String> otherActiveIds(String prefix, String desiredId);

    void disable(String id, Instant disabledAt);

    void register(OAuthClient client);

    void changeSecret(String id, String encodedSecret, Instant expiresAt);
}
