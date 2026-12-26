package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.SigningKeyRepository.KeyMetadata;
import com.vkplatform.iam.session.domain.SigningKeyStatus;
import com.vkplatform.iam.session.infrastructure.persistence.entity.SigningKeyEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

interface SpringDataSigningKeyRepository extends JpaRepository<SigningKeyEntity, String> {
    Optional<KeyMetadata> findMetadataById(String id);

    Optional<SigningKeyEntity> findByStatus(SigningKeyStatus status);

    List<PublicKeyView> findByStatusOrStatusAndPublishUntilAfterOrderByActivatedAtDesc(
            SigningKeyStatus active, SigningKeyStatus retiring, Instant now
    );

    interface PublicKeyView {
        String getId();

        byte[] getPublicKeyX509();
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SigningKeyEntity> findLockedByStatus(SigningKeyStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SigningKeyEntity> findLockedById(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<SigningKeyEntity> findLockedByProtectionKeyVersionNotOrderByIdAsc(
            String protectionKeyVersion,
            Pageable pageable
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<SigningKeyEntity> findLockedByStatusAndPublishUntilLessThanEqualOrderByIdAsc(
            SigningKeyStatus status,
            Instant now
    );
}
