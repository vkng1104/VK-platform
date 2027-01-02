package com.vkplatform.iam.verification.infrastructure.persistence.repository;

import com.vkplatform.iam.verification.infrastructure.persistence.entity.EmailVerificationChallengeEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.QueryHints;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

interface SpringDataEmailVerificationChallengeRepository extends
        JpaRepository<EmailVerificationChallengeEntity, UUID>,
        JpaSpecificationExecutor<EmailVerificationChallengeEntity> {
    /** Hibernate reads this lock timeout as "skip locked rows". */
    String SKIP_LOCKED = "-2";

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<EmailVerificationChallengeEntity> findById(UUID id);

    /**
     * Only cleanup uses this. It locks the rows it finds and skips those already locked, so it
     * cannot deadlock with a start, a verification or another cleanup.
     */
    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
    <S extends EmailVerificationChallengeEntity, R> R findBy(
            Specification<EmailVerificationChallengeEntity> specification,
            Function<? super SpecificationFluentQuery<S>, R> query
    );
}
