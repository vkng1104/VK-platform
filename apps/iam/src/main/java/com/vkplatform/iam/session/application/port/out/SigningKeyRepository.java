package com.vkplatform.iam.session.application.port.out;

import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SigningKeyRepository {
    record KeyMetadata(
            String id, String algorithm, SigningKeyStatus status, Instant activatedAt,
            Instant publishUntil, Instant retiredAt, Instant compromisedAt
    ) {
    }

    Optional<KeyMetadata> findMetadataById(String id);

    Optional<SigningKey> findByStatus(SigningKeyStatus status);

    List<PublishedKey> published(SigningKeyStatus active, SigningKeyStatus retiring, Instant now);

    record PublishedKey(String id, byte[] publicKeyX509) {
    }

    Optional<SigningKey> lockByStatus(SigningKeyStatus status);

    Optional<SigningKey> lockById(String id);

    List<SigningKey> lockExpired(SigningKeyStatus status, Instant deadline);

    List<SigningKey> lockNotProtectedBy(String version, int limit);

    void insert(SigningKey key);

    void update(SigningKey key);

    void flush();
}
