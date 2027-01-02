package com.vkplatform.iam.verification.application.service;

import com.vkplatform.iam.verification.api.EmailVerificationOperations;
import com.vkplatform.iam.verification.api.command.StartEmailVerification;
import com.vkplatform.iam.verification.api.command.StartSignInEmailVerification;
import com.vkplatform.iam.verification.api.command.VerifyEmailCode;
import com.vkplatform.iam.verification.api.result.EmailVerified;
import com.vkplatform.iam.verification.api.result.VerificationChallengeStarted;
import com.vkplatform.iam.verification.application.port.out.EmailVerificationChallengeRepository;
import com.vkplatform.iam.verification.application.port.out.EmailVerificationOperationGuardRepository;
import com.vkplatform.iam.verification.application.port.out.VerificationCodeGenerator;
import com.vkplatform.iam.verification.application.port.out.VerificationCodeHasher;
import com.vkplatform.iam.verification.application.port.out.VerificationEmailSender;
import com.vkplatform.iam.verification.application.port.out.VerificationStartRateLimiter;
import com.vkplatform.iam.verification.domain.EmailAddress;
import com.vkplatform.iam.verification.domain.EmailDeliveryStatus;
import com.vkplatform.iam.verification.domain.VerificationChallenge;
import com.vkplatform.iam.verification.domain.VerificationCode;
import com.vkplatform.iam.verification.domain.VerificationFailure;
import com.vkplatform.iam.verification.domain.VerificationPolicy;
import com.vkplatform.iam.verification.domain.VerificationPurpose;
import org.springframework.transaction.support.TransactionOperations;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Starts and verifies email verification challenges.
 *
 * <p>Transactions are explicit because each use case needs a boundary narrower than the method.
 * A start passes the rate limits before it opens one, so a refused start costs the database
 * nothing. It then registers its challenge in a transaction that takes the operation guard first,
 * and sends the email and records the delivery outcome outside it, so the guard is never held
 * while the email provider is called. A verification validates its input before it opens a transaction
 * and reports a wrong code only after that transaction ends, so the failed attempt stays recorded.
 * Both join a transaction the caller already has.
 */
public final class EmailVerificationService implements EmailVerificationOperations {
    private static final Pattern UUID_V4 = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"
    );

    private final EmailVerificationChallengeRepository challenges;
    private final EmailVerificationOperationGuardRepository operationGuards;
    private final VerificationStartRateLimiter rateLimiter;
    private final TransactionOperations transactions;
    private final VerificationEmailSender sender;
    private final Clock clock;
    private final VerificationCodeGenerator codeGenerator;
    private final VerificationCodeHasher hasher;
    private final VerificationPolicy policy;

    public EmailVerificationService(
            EmailVerificationChallengeRepository challenges,
            EmailVerificationOperationGuardRepository operationGuards,
            VerificationStartRateLimiter rateLimiter,
            TransactionOperations transactions,
            VerificationEmailSender sender,
            Clock clock,
            VerificationCodeGenerator codeGenerator,
            VerificationCodeHasher hasher,
            VerificationPolicy policy
    ) {
        this.challenges = Objects.requireNonNull(challenges);
        this.operationGuards = Objects.requireNonNull(operationGuards);
        this.rateLimiter = Objects.requireNonNull(rateLimiter);
        this.transactions = Objects.requireNonNull(transactions);
        this.sender = Objects.requireNonNull(sender);
        this.clock = Objects.requireNonNull(clock);
        this.codeGenerator = Objects.requireNonNull(codeGenerator);
        this.hasher = Objects.requireNonNull(hasher);
        this.policy = Objects.requireNonNull(policy);
    }

    @Override
    public VerificationChallengeStarted start(StartEmailVerification command) {
        EmailAddress email = new EmailAddress(command.email());
        VerificationPurpose purpose = VerificationPurpose.fromWireValue(command.purpose());
        if (purpose != VerificationPurpose.RESTRICTED_RESOURCE_ACCESS) {
            throw VerificationFailure.invalidPurpose();
        }
        return start(email, purpose, command.requesterAddress());
    }

    @Override
    public VerificationChallengeStarted startSignIn(StartSignInEmailVerification command) {
        return start(
                new EmailAddress(command.email()),
                VerificationPurpose.SIGN_IN,
                command.requesterAddress()
        );
    }

    private VerificationChallengeStarted start(
            EmailAddress email,
            VerificationPurpose purpose,
            String requesterAddress
    ) {
        UUID id = UUID.randomUUID();
        byte[] emailFingerprint = hasher.emailFingerprint(email);
        byte[] requesterFingerprint = requesterFingerprint(requesterAddress);
        rateLimiter.acquire(id, emailFingerprint, requesterFingerprint).ifPresent(wait -> {
            throw VerificationFailure.rateLimited(clock.instant().plus(wait));
        });

        VerificationCode code = codeGenerator.generate();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(policy.challengeTtl());
        Instant resendAt = now.plus(policy.resendCooldown());

        VerificationChallenge challenge = VerificationChallenge.pending(
                id,
                purpose,
                emailFingerprint,
                requesterFingerprint,
                hasher.codeDigest(id, purpose, code),
                policy.maxAttempts(),
                expiresAt,
                resendAt,
                now
        );
        transactions.executeWithoutResult(status -> createPending(challenge));

        try {
            sender.send(email, code, expiresAt);
        } catch (RuntimeException exception) {
            try {
                challenges.markFailed(id);
            } catch (RuntimeException markFailure) {
                exception.addSuppressed(markFailure);
            }
            throw VerificationFailure.deliveryUnavailable(exception);
        }
        challenges.markSent(id, clock.instant());

        return new VerificationChallengeStarted(id, email.masked(), expiresAt, resendAt);
    }

    /**
     * Makes this the email's only active challenge of its purpose. The operation guard stops two
     * starts from both leaving one active.
     */
    private void createPending(VerificationChallenge challenge) {
        operationGuards.lock();
        challenges.invalidateActive(challenge.emailFingerprint(), challenge.purpose(), challenge.createdAt());
        challenges.create(challenge);
    }

    @Override
    public EmailVerified verify(VerifyEmailCode command) {
        return verify(command, VerificationPurpose.RESTRICTED_RESOURCE_ACCESS);
    }

    @Override
    public EmailVerified verifySignIn(VerifyEmailCode command) {
        return verify(command, VerificationPurpose.SIGN_IN);
    }

    private EmailVerified verify(VerifyEmailCode command, VerificationPurpose purpose) {
        String idValue = command.verificationId();
        if (idValue == null || !UUID_V4.matcher(idValue.strip()).matches()) {
            throw VerificationFailure.invalidId();
        }
        VerificationCode code = new VerificationCode(command.code());
        UUID id = UUID.fromString(idValue);
        Instant now = clock.instant();
        byte[] candidateDigest = hasher.codeDigest(id, purpose, code);
        Optional<VerificationChallenge> verified = transactions.execute(
                status -> attempt(id, candidateDigest, now)
        );
        // Rejecting only after the transaction callback ends ensures a joined transaction (such as
        // in PasswordlessIdentityService.verifySignIn) is not marked rollback-only by the template,
        // allowing the recorded failed attempt to be committed.
        if (verified == null || verified.isEmpty()) {
            throw VerificationFailure.invalidOrExpiredCode();
        }
        return new EmailVerified(
                id,
                verified.get().purpose().wireValue(),
                now,
                verified.get().emailFingerprint()
        );
    }

    /**
     * Checks one code attempt with the challenge locked. A wrong code against a challenge that
     * still accepts attempts uses up one attempt; every other rejection leaves it unchanged.
     */
    private Optional<VerificationChallenge> attempt(UUID id, byte[] candidateDigest, Instant now) {
        VerificationChallenge challenge = challenges.findLockedById(id).orElse(null);
        if (challenge == null || !acceptsAttempts(challenge, now)) {
            return Optional.empty();
        }

        if (!MessageDigest.isEqual(challenge.otpDigest(), candidateDigest)) {
            challenges.recordFailedAttempt(challenge.failAttempt());
            return Optional.empty();
        }

        VerificationChallenge verified = challenge.verify(now);
        challenges.recordVerification(verified);
        return Optional.of(verified);
    }

    private static boolean acceptsAttempts(VerificationChallenge challenge, Instant now) {
        return challenge.deliveryStatus() == EmailDeliveryStatus.SENT
                && challenge.invalidatedAt() == null
                && challenge.verifiedAt() == null
                && now.isBefore(challenge.expiresAt())
                && challenge.attemptCount() < challenge.maxAttempts();
    }

    private byte[] requesterFingerprint(String requesterAddress) {
        if (requesterAddress == null || requesterAddress.isBlank()) {
            return null;
        }
        return hasher.requesterFingerprint(requesterAddress.strip());
    }
}
