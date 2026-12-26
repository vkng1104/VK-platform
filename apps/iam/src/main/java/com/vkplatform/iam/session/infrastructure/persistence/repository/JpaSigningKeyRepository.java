package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.SigningKeyRepository;
import com.vkplatform.iam.session.domain.SigningKey;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import com.vkplatform.iam.session.infrastructure.persistence.entity.SigningKeyEntity;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
class JpaSigningKeyRepository implements SigningKeyRepository {
    private final SpringDataSigningKeyRepository rows;

    JpaSigningKeyRepository(SpringDataSigningKeyRepository rows) {
        this.rows = rows;
    }

    @Override
    public Optional<KeyMetadata> findMetadataById(String id) {
        return rows.findMetadataById(id);
    }

    @Override
    public Optional<SigningKey> findByStatus(SigningKeyStatus status) {
        return rows.findByStatus(status).map(SigningKeyEntity::toDomain);
    }

    @Override
    public List<PublishedKey> published(SigningKeyStatus active, SigningKeyStatus retiring, Instant now) {
        return rows.findByStatusOrStatusAndPublishUntilAfterOrderByActivatedAtDesc(active, retiring, now)
                .stream().map(row -> new PublishedKey(row.getId(), row.getPublicKeyX509())).toList();
    }

    @Override
    public Optional<SigningKey> lockByStatus(SigningKeyStatus status) {
        return rows.findLockedByStatus(status).map(SigningKeyEntity::toDomain);
    }

    @Override
    public Optional<SigningKey> lockById(String id) {
        return rows.findLockedById(id).map(SigningKeyEntity::toDomain);
    }

    @Override
    public List<SigningKey> lockExpired(SigningKeyStatus status, Instant deadline) {
        return rows.findLockedByStatusAndPublishUntilLessThanEqualOrderByIdAsc(status, deadline)
                .stream().map(SigningKeyEntity::toDomain).toList();
    }

    @Override
    public List<SigningKey> lockNotProtectedBy(String version, int limit) {
        return rows.findLockedByProtectionKeyVersionNotOrderByIdAsc(version, PageRequest.of(0, limit))
                .stream().map(SigningKeyEntity::toDomain).toList();
    }

    @Override
    public void insert(SigningKey key) {
        rows.save(new SigningKeyEntity(key));
    }

    @Override
    public void update(SigningKey key) {
        // The service locked this row in the same transaction, so it is already managed.
        rows.getReferenceById(key.id()).apply(key);
    }

    @Override
    public void flush() {
        rows.flush();
    }
}
