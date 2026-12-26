package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.SigningKeyOperationGuardRepository;
import org.springframework.stereotype.Repository;

@Repository
class JpaSigningKeyOperationGuardRepository implements SigningKeyOperationGuardRepository {
    private final SpringDataSigningKeyOperationGuardRepository rows;

    JpaSigningKeyOperationGuardRepository(SpringDataSigningKeyOperationGuardRepository rows) {
        this.rows = rows;
    }

    @Override
    public void lock(short id) {
        rows.findLockedById(id)
                .orElseThrow(() -> new IllegalStateException("signing-key operation guard is missing"));
    }
}
