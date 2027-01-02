package com.vkplatform.iam.verification.infrastructure.ratelimit;

import com.vkplatform.iam.verification.application.port.out.VerificationStartRateLimiter;
import com.vkplatform.iam.verification.domain.VerificationFailure;
import com.vkplatform.iam.verification.domain.VerificationPolicy;
import com.vkplatform.iam.verification.domain.VerificationPolicy.Limit;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Counts starts in Redis, so that a refused one never reaches the database or the email provider.
 * All limits are checked in one script, which needs a single Redis primary: a cluster would spread
 * the keys over several nodes.
 */
@Component
@ConditionalOnProperty(name = "iam.email.provider", havingValue = "gmail")
public class RedisVerificationStartRateLimiter implements VerificationStartRateLimiter {
    private static final Logger LOGGER = LoggerFactory.getLogger(RedisVerificationStartRateLimiter.class);
    private static final String KEY_PREFIX = "iam:verification:";
    private static final double NEARLY_USED_UP = 0.8;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ACQUIRE = RedisScript.of(
            new ClassPathResource("redis/acquire-verification-start.lua"),
            List.class
    );

    private final StringRedisTemplate redis;
    private final VerificationPolicy policy;
    private final MeterRegistry metrics;

    public RedisVerificationStartRateLimiter(
            StringRedisTemplate redis,
            VerificationPolicy policy,
            MeterRegistry metrics
    ) {
        this.redis = Objects.requireNonNull(redis);
        this.policy = Objects.requireNonNull(policy);
        this.metrics = Objects.requireNonNull(metrics);
    }

    @Override
    public Optional<Duration> acquire(UUID startId, byte[] emailFingerprint, byte[] requesterFingerprint) {
        List<CountedLimit> limits = limits(emailFingerprint, requesterFingerprint);
        long startedAt = System.nanoTime();
        List<?> answer;
        try {
            answer = redis.execute(
                    ACQUIRE,
                    limits.stream().map(CountedLimit::key).toList(),
                    arguments(startId, limits)
            );
        } catch (DataAccessException exception) {
            record("unavailable", "none", startedAt);
            throw VerificationFailure.rateLimitUnavailable(exception);
        }

        long wait = (Long) answer.get(0);
        if (wait > 0) {
            int refusedBy = Math.toIntExact((Long) answer.get(1));
            record("refused", limits.get(refusedBy - 1).name(), startedAt);
            return Optional.of(Duration.ofMillis(wait));
        }
        record("allowed", "none", startedAt);
        warnWhenNearlyUsedUp((Long) answer.get(2));
        return Optional.empty();
    }

    /** The total comes last, because the script reports how many starts the last set holds. */
    private List<CountedLimit> limits(byte[] emailFingerprint, byte[] requesterFingerprint) {
        List<CountedLimit> limits = new ArrayList<>();
        String email = KEY_PREFIX + "email:" + HexFormat.of().formatHex(emailFingerprint);
        limits.add(new CountedLimit("resend", email, new Limit(1, policy.resendCooldown())));
        limits.add(new CountedLimit("email", email, policy.emailLimit()));
        if (requesterFingerprint != null) {
            String visitor = KEY_PREFIX + "visitor:" + HexFormat.of().formatHex(requesterFingerprint);
            limits.add(new CountedLimit("visitor", visitor, policy.visitorLimit()));
            limits.add(new CountedLimit("visitor_daily", visitor, policy.visitorDailyLimit()));
        }
        limits.add(new CountedLimit("total", KEY_PREFIX + "total", policy.totalLimit()));
        return limits;
    }

    private static Object[] arguments(UUID startId, List<CountedLimit> limits) {
        List<String> arguments = new ArrayList<>();
        arguments.add(startId.toString());
        for (CountedLimit counted : limits) {
            arguments.add(Integer.toString(counted.limit().starts()));
            arguments.add(Long.toString(counted.limit().window().toMillis()));
        }
        return arguments.toArray();
    }

    private void record(String outcome, String limit, long startedAt) {
        metrics.timer("iam.verification.rate.limit", "outcome", outcome, "limit", limit)
                .record(Duration.ofNanos(System.nanoTime() - startedAt));
    }

    /** Once everyone's codes are used up nobody can sign in, so this leaves time to react. */
    private void warnWhenNearlyUsedUp(long total) {
        int limit = policy.totalLimit().starts();
        if (total >= Math.ceil(limit * NEARLY_USED_UP)) {
            LOGGER.warn("Verification codes are nearly used up; sent={}; limit={}", total, limit);
        }
    }

    private record CountedLimit(String name, String key, Limit limit) {
    }
}
