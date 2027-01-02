package com.vkplatform.iam.verification.infrastructure.persistence.repository;

import com.vkplatform.iam.verification.application.port.out.ActiveChallengeExistsException;
import com.vkplatform.iam.verification.domain.EmailDeliveryStatus;
import com.vkplatform.iam.verification.domain.VerificationChallenge;
import com.vkplatform.iam.verification.domain.VerificationPurpose;
import com.vkplatform.iam.verification.infrastructure.persistence.entity.EmailVerificationChallengeEntity_;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "iam.email.cleanup-enabled=false"
})
class JpaEmailVerificationChallengeRepositoryIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-08T03:00:00Z");

    @Autowired
    private JpaEmailVerificationChallengeRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.update("DELETE FROM iam_identity.email_verification_challenges");
        statistics().clear();
    }

    @Test
    void flywaySchemaMatchesTheGeneratedMetamodel() {
        assertThat(EmailVerificationChallengeEntity_.id).isNotNull();
        assertThat(EmailVerificationChallengeEntity_.createdAt).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('iam_identity.email_verification_challenges')::text",
                String.class
        )).isEqualTo("iam_identity.email_verification_challenges");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.email_verification_challenges')::text",
                String.class
        )).isNull();

        VerificationChallenge invalid = pending(bytes(55), new byte[31], NOW);
        assertThatThrownBy(() -> repository.create(invalid))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void createsAChallengeAndFindsItLocked() {
        VerificationChallenge restricted = pending(bytes(1), bytes(3), NOW);
        VerificationChallenge signIn = VerificationChallenge.pending(
                UUID.randomUUID(),
                VerificationPurpose.SIGN_IN,
                bytes(4),
                bytes(5),
                5,
                NOW.plusSeconds(300),
                NOW.plusSeconds(60),
                NOW
        );

        repository.create(restricted);
        repository.create(signIn);

        assertThat(repository.findLockedById(restricted.id())).get()
                .usingRecursiveComparison()
                .isEqualTo(restricted);
        assertThat(repository.findLockedById(signIn.id())).get()
                .usingRecursiveComparison()
                .isEqualTo(signIn);
        assertThat(text("purpose", restricted.id())).isEqualTo("restricted_resource_access");
        assertThat(text("purpose", signIn.id())).isEqualTo("sign_in");
        assertThat(text("delivery_status", restricted.id())).isEqualTo("pending");
        assertThat(integer("attempt_count", restricted.id())).isZero();
        assertThat(repository.findLockedById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void locksTheChallengeUntilTheTransactionEnds() throws Exception {
        VerificationChallenge challenge = pending(bytes(6), bytes(8), NOW);
        repository.create(challenge);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(repository.findLockedById(challenge.id())).isPresent();
            assertThatThrownBy(() -> lockWithoutWaiting(challenge.id()))
                    .isInstanceOfSatisfying(SQLException.class, failure ->
                            assertThat(failure.getSQLState()).isEqualTo("55P03"));
        });

        lockWithoutWaiting(challenge.id());
    }

    @Test
    void invalidatesOnlyTheEmailsActiveChallengeOfThePurpose() {
        byte[] email = bytes(61);
        Instant earlier = NOW.minus(Duration.ofMinutes(4));
        VerificationChallenge sentActive = stored(
                email, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, earlier, EmailDeliveryStatus.SENT, null, null
        );
        VerificationChallenge verified = stored(
                email, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, earlier, EmailDeliveryStatus.SENT, earlier, null
        );
        VerificationChallenge alreadyInvalidated = stored(
                email, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, earlier, EmailDeliveryStatus.SENT, null, earlier
        );
        VerificationChallenge otherPurpose = stored(
                email, VerificationPurpose.SIGN_IN, earlier, EmailDeliveryStatus.SENT, null, null
        );
        VerificationChallenge otherEmail = pending(bytes(63), bytes(64), earlier);
        for (VerificationChallenge challenge : List.of(
                sentActive, verified, alreadyInvalidated, otherPurpose, otherEmail
        )) {
            repository.create(challenge);
        }

        int invalidated = repository.invalidateActive(email, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, NOW);

        assertThat(invalidated).isEqualTo(1);
        assertThat(timestamp("invalidated_at", sentActive.id())).isEqualTo(NOW);
        assertThat(timestamp("invalidated_at", verified.id())).isNull();
        assertThat(timestamp("invalidated_at", alreadyInvalidated.id())).isEqualTo(earlier);
        assertThat(timestamp("invalidated_at", otherPurpose.id())).isNull();
        assertThat(timestamp("invalidated_at", otherEmail.id())).isNull();
        assertThat(repository.invalidateActive(email, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, NOW))
                .isZero();
    }

    @Test
    void allowsOneActiveChallengePerEmailAndPurpose() {
        repository.create(pending(bytes(65), bytes(66), NOW));

        assertThatThrownBy(() -> repository.create(pending(bytes(65), bytes(67), NOW)))
                .isInstanceOf(ActiveChallengeExistsException.class);

        repository.invalidateActive(bytes(65), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, NOW);
        repository.create(pending(bytes(65), bytes(67), NOW));
        assertThat(challengeIds()).hasSize(2);
    }

    @Test
    void cleanupSkipsAChallengeThatIsInUseInsteadOfWaiting() throws Exception {
        Instant old = NOW.minus(Duration.ofDays(3));
        VerificationChallenge inUse = pending(bytes(68), bytes(66), old);
        VerificationChallenge free = pending(bytes(69), bytes(66), old.plusSeconds(1));
        repository.create(inUse);
        repository.create(free);

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            int deleted = new TransactionTemplate(transactionManager).execute(status -> {
                repository.findLockedById(inUse.id());
                try {
                    return executor.submit(() -> repository.deleteTerminalBefore(NOW, 10)).get(5, TimeUnit.SECONDS);
                } catch (Exception exception) {
                    throw new AssertionError("cleanup waited for the locked challenge", exception);
                }
            });
            assertThat(deleted).isEqualTo(1);
        }
        assertThat(challengeIds()).containsExactly(inUse.id());
    }

    @Test
    void appliesDeliveryTransitionsOnlyFromPendingState() {
        VerificationChallenge sent = pending(bytes(70), bytes(72), NOW);
        VerificationChallenge failed = pending(bytes(73), bytes(75), NOW.plusSeconds(2));
        VerificationChallenge invalidated = pending(bytes(76), bytes(77), NOW);
        repository.create(sent);
        repository.create(failed);
        repository.create(invalidated);
        repository.invalidateActive(bytes(76), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, NOW.plusSeconds(1));

        repository.markSent(sent.id(), NOW.plusSeconds(3));
        repository.markFailed(failed.id());

        assertThat(text("delivery_status", sent.id())).isEqualTo("sent");
        assertThat(timestamp("sent_at", sent.id())).isEqualTo(NOW.plusSeconds(3));
        assertThat(text("delivery_status", failed.id())).isEqualTo("failed");
        assertThat(timestamp("sent_at", failed.id())).isNull();
        assertThatThrownBy(() -> repository.markSent(sent.id(), NOW.plusSeconds(4)))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> repository.markFailed(failed.id()))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> repository.markSent(invalidated.id(), NOW.plusSeconds(4)))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        assertThat(text("delivery_status", invalidated.id())).isEqualTo("pending");
        repository.markFailed(invalidated.id());
        assertThat(text("delivery_status", invalidated.id())).isEqualTo("failed");
        assertThatThrownBy(() -> repository.markFailed(UUID.randomUUID()))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void storesFailedAttemptsAndAVerificationWithoutReadingTheLockedRowAgain() {
        VerificationChallenge challenge = pending(bytes(80), bytes(82), NOW);
        repository.create(challenge);
        repository.markSent(challenge.id(), NOW.plusSeconds(1));
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        statistics().clear();
        transactions.executeWithoutResult(status -> repository.recordFailedAttempt(
                repository.findLockedById(challenge.id()).orElseThrow().failAttempt()
        ));
        assertThat(statistics().getPrepareStatementCount()).isEqualTo(2);
        transactions.executeWithoutResult(status -> repository.recordVerification(
                repository.findLockedById(challenge.id()).orElseThrow().verify(NOW.plusSeconds(5))
        ));

        assertThat(integer("attempt_count", challenge.id())).isEqualTo(1);
        assertThat(timestamp("verified_at", challenge.id())).isEqualTo(NOW.plusSeconds(5));
        assertThat(text("delivery_status", challenge.id())).isEqualTo("sent");
        assertThatThrownBy(() -> repository.recordFailedAttempt(pending(bytes(83), bytes(84), NOW)))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasMessageContaining("email verification challenge does not exist");
    }

    @Test
    void deletesOneBoundedBatchOfTerminalChallengesOldestFirst() {
        Instant cutoff = NOW.minus(Duration.ofHours(24));
        Instant old = cutoff.minus(Duration.ofHours(24));
        Instant longLived = NOW.plus(Duration.ofDays(30));
        VerificationChallenge expired = pending(bytes(90), bytes(91), old);
        VerificationChallenge verified = withExpiry(stored(
                bytes(92), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, old.plusSeconds(1),
                EmailDeliveryStatus.SENT, old.plusSeconds(2), null
        ), longLived);
        VerificationChallenge invalidated = withExpiry(stored(
                bytes(93), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, old.plusSeconds(2),
                EmailDeliveryStatus.PENDING, null, old.plusSeconds(3)
        ), longLived);
        VerificationChallenge failed = withExpiry(stored(
                bytes(94), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, old.plusSeconds(3),
                EmailDeliveryStatus.FAILED, null, null
        ), longLived);
        VerificationChallenge oldButOpen = withExpiry(stored(
                bytes(95), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, old,
                EmailDeliveryStatus.SENT, null, null
        ), longLived);
        VerificationChallenge verifiedAfterCutoff = withExpiry(stored(
                bytes(96), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, old,
                EmailDeliveryStatus.SENT, cutoff, null
        ), longLived);
        VerificationChallenge failedAfterCutoff = stored(
                bytes(97), VerificationPurpose.RESTRICTED_RESOURCE_ACCESS, cutoff,
                EmailDeliveryStatus.FAILED, null, null
        );
        VerificationChallenge active = pending(bytes(98), bytes(99), NOW);
        for (VerificationChallenge challenge : List.of(
                failed, active, verified, failedAfterCutoff, expired, verifiedAfterCutoff, invalidated, oldButOpen
        )) {
            repository.create(challenge);
        }

        assertThat(repository.deleteTerminalBefore(cutoff, 2)).isEqualTo(2);
        assertThat(challengeIds()).doesNotContain(expired.id(), verified.id());
        assertThat(repository.deleteTerminalBefore(cutoff, 2)).isEqualTo(2);
        assertThat(repository.deleteTerminalBefore(cutoff, 2)).isZero();
        assertThat(challengeIds()).containsExactlyInAnyOrder(
                oldButOpen.id(),
                verifiedAfterCutoff.id(),
                failedAfterCutoff.id(),
                active.id()
        );
        assertThatThrownBy(() -> repository.deleteTerminalBefore(cutoff, 0))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    private void lockWithoutWaiting(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id FROM iam_identity.email_verification_challenges WHERE id = ? FOR UPDATE NOWAIT"
            )) {
                statement.setObject(1, id);
                statement.executeQuery().close();
            } finally {
                connection.rollback();
            }
        }
    }

    private List<UUID> challengeIds() {
        return jdbcTemplate.queryForList(
                "SELECT id FROM iam_identity.email_verification_challenges",
                UUID.class
        );
    }

    private Integer integer(String column, UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM iam_identity.email_verification_challenges WHERE id = ?",
                Integer.class,
                id
        );
    }

    private String text(String column, UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM iam_identity.email_verification_challenges WHERE id = ?",
                String.class,
                id
        );
    }

    private Instant timestamp(String column, UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM iam_identity.email_verification_challenges WHERE id = ?",
                Instant.class,
                id
        );
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private static VerificationChallenge pending(
            byte[] emailFingerprint,
            byte[] digest,
            Instant createdAt
    ) {
        return VerificationChallenge.pending(
                UUID.randomUUID(),
                VerificationPurpose.RESTRICTED_RESOURCE_ACCESS,
                emailFingerprint,
                digest,
                5,
                createdAt.plusSeconds(300),
                createdAt.plusSeconds(60),
                createdAt
        );
    }

    private static VerificationChallenge stored(
            byte[] emailFingerprint,
            VerificationPurpose purpose,
            Instant createdAt,
            EmailDeliveryStatus deliveryStatus,
            Instant verifiedAt,
            Instant invalidatedAt
    ) {
        return new VerificationChallenge(
                UUID.randomUUID(),
                purpose,
                emailFingerprint,
                bytes(100),
                0,
                5,
                createdAt.plusSeconds(300),
                createdAt.plusSeconds(60),
                deliveryStatus,
                deliveryStatus == EmailDeliveryStatus.SENT ? createdAt : null,
                verifiedAt,
                invalidatedAt,
                createdAt
        );
    }

    private static VerificationChallenge withExpiry(VerificationChallenge challenge, Instant expiresAt) {
        return new VerificationChallenge(
                challenge.id(),
                challenge.purpose(),
                challenge.emailFingerprint(),
                challenge.otpDigest(),
                challenge.attemptCount(),
                challenge.maxAttempts(),
                expiresAt,
                challenge.resendNotBefore(),
                challenge.deliveryStatus(),
                challenge.sentAt(),
                challenge.verifiedAt(),
                challenge.invalidatedAt(),
                challenge.createdAt()
        );
    }

    private static byte[] bytes(int value) {
        byte[] result = new byte[32];
        Arrays.fill(result, (byte) value);
        return result;
    }
}
