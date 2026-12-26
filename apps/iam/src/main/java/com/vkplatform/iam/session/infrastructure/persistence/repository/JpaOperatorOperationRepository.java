package com.vkplatform.iam.session.infrastructure.persistence.repository;

import com.vkplatform.iam.session.application.port.out.OperatorOperationRepository;
import com.vkplatform.iam.session.infrastructure.persistence.entity.OperatorOperationEntity;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
class JpaOperatorOperationRepository implements OperatorOperationRepository {
    private final SpringDataOperatorOperationRepository rows;

    JpaOperatorOperationRepository(SpringDataOperatorOperationRepository rows) {
        this.rows = rows;
    }

    @Override
    public Optional<CompletedOperation> find(String operationId) {
        return rows.findById(operationId).map(OperatorOperationEntity::toDomain);
    }

    @Override
    public void record(CompletedOperation operation) {
        rows.save(new OperatorOperationEntity(operation));
    }
}
