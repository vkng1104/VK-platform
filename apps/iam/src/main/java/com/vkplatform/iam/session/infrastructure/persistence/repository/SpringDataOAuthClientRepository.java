package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.infrastructure.persistence.entity.OAuthClientEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

interface SpringDataOAuthClientRepository extends JpaRepository<OAuthClientEntity, String> {
    Optional<OAuthClientEntity> findByClientIdAndDisabledAtIsNull(String clientId);

    Optional<OAuthClientEntity> findByIdAndDisabledAtIsNull(String id);

    interface ClientId {
        String getId();
    }

    List<ClientId> findFirst100ByIdStartingWithAndIdNotAndDisabledAtIsNullOrderById(
            String prefix, String id
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OAuthClientEntity> findLockedByClientIdAndDisabledAtIsNull(String clientId);
}
