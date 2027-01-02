package com.vkplatform.iam.verification.infrastructure.persistence.repository;

import com.vkplatform.iam.verification.application.port.out.ActiveChallengeExistsException;
import com.vkplatform.iam.verification.application.port.out.EmailVerificationChallengeRepository;
import com.vkplatform.iam.verification.domain.VerificationChallenge;
import com.vkplatform.iam.verification.domain.VerificationPurpose;
import com.vkplatform.iam.verification.infrastructure.persistence.entity.EmailVerificationChallengeEntity;
import com.vkplatform.iam.verification.infrastructure.persistence.entity.EmailVerificationChallengeEntity_;
import com.vkplatform.iam.verification.infrastructure.persistence.specification.EmailVerificationChallengeSpecifications;
import com.vkplatform.iam.verification.infrastructure.persistence.specification.EmailVerificationChallengeUpdates;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaEmailVerificationChallengeRepository implements EmailVerificationChallengeRepository {
    private static final Sort CLEANUP_ORDER = Sort.by(
            Sort.Order.asc(EmailVerificationChallengeEntity_.CREATED_AT),
            Sort.Order.asc(EmailVerificationChallengeEntity_.ID)
    );

    private static final String ONE_ACTIVE_CHALLENGE = "email_verification_challenges_active_uidx";

    private final SpringDataEmailVerificationChallengeRepository challenges;

    JpaEmailVerificationChallengeRepository(SpringDataEmailVerificationChallengeRepository challenges) {
        this.challenges = challenges;
    }

    @Override
    @Transactional
    public Optional<VerificationChallenge> findLockedById(UUID id) {
        return challenges.findById(id).map(EmailVerificationChallengeEntity::toDomain);
    }

    @Override
    @Transactional
    public void create(VerificationChallenge challenge) {
        try {
            challenges.saveAndFlush(new EmailVerificationChallengeEntity(challenge));
        } catch (DataIntegrityViolationException exception) {
            if (exception.getCause() instanceof ConstraintViolationException violation
                    && ONE_ACTIVE_CHALLENGE.equals(violation.getConstraintName())) {
                throw new ActiveChallengeExistsException(exception);
            }
            throw exception;
        }
    }

    @Override
    @Transactional
    public int invalidateActive(byte[] emailFingerprint, VerificationPurpose purpose, Instant invalidatedAt) {
        return Math.toIntExact(challenges.update(EmailVerificationChallengeUpdates.invalidateActive(
                emailFingerprint,
                purpose,
                invalidatedAt
        )));
    }

    @Override
    @Transactional
    public void markSent(UUID id, Instant sentAt) {
        long changed = challenges.update(EmailVerificationChallengeUpdates.markSent(id, sentAt));
        requireSingleStateTransition(changed);
    }

    @Override
    @Transactional
    public void markFailed(UUID id) {
        long changed = challenges.update(EmailVerificationChallengeUpdates.markFailed(id));
        requireSingleStateTransition(changed);
    }

    @Override
    @Transactional
    public void recordFailedAttempt(VerificationChallenge failed) {
        applyLocked(failed);
    }

    @Override
    @Transactional
    public void recordVerification(VerificationChallenge verified) {
        applyLocked(verified);
    }

    @Override
    @Transactional
    public int deleteTerminalBefore(Instant cutoff, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("email verification cleanup batch size must be positive");
        }

        List<EmailVerificationChallengeEntity> candidates = challenges.findBy(
                EmailVerificationChallengeSpecifications.terminalBefore(cutoff),
                query -> query
                        .sortBy(CLEANUP_ORDER)
                        .limit(limit)
                        .all()
        );
        if (candidates.isEmpty()) {
            return 0;
        }

        challenges.deleteAllInBatch(candidates);
        return candidates.size();
    }

    /** {@code findById} takes the row lock; a row this transaction already locked is not read again. */
    private void applyLocked(VerificationChallenge challenge) {
        challenges.findById(challenge.id())
                .orElseThrow(() -> new IllegalStateException("email verification challenge does not exist"))
                .apply(challenge);
    }

    private static void requireSingleStateTransition(long changed) {
        if (changed != 1) {
            throw new IllegalStateException("email verification challenge state changed unexpectedly");
        }
    }
}
