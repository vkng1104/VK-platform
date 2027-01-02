package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.OAuthClientOperationGuardRepository;
import org.springframework.stereotype.Repository;

@Repository
class JpaOAuthClientOperationGuardRepository implements OAuthClientOperationGuardRepository {
    private final SpringDataOAuthClientOperationGuardRepository rows;

    JpaOAuthClientOperationGuardRepository(SpringDataOAuthClientOperationGuardRepository rows) {
        this.rows = rows;
    }

    @Override
    public void lock(short id) {
        rows.findLockedById(id)
                .orElseThrow(() -> new IllegalStateException("OAuth client operation guard is missing"));
    }
}
