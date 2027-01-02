package com.vkplatform.iam.verification.infrastructure.ratelimit;

import com.vkplatform.iam.verification.domain.VerificationPolicy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

/** Seeds past starts straight into Redis, because the script reads the time from Redis itself. */
@SpringBootTest(properties = "iam.email.cleanup-enabled=false")
@ExtendWith(OutputCaptureExtension.class)
class RedisVerificationStartRateLimiterIntegrationTest {
    private static final byte[] EMAIL = bytes(1);
    private static final byte[] VISITOR = bytes(2);
    private static final String EMAIL_KEY = "iam:verification:email:" + "01".repeat(32);
    private static final String VISITOR_KEY = "iam:verification:visitor:" + "02".repeat(32);
    private static final String TOTAL_KEY = "iam:verification:total";

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private VerificationPolicy policy;

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private RedisVerificationStartRateLimiter limiter;

    @BeforeEach
    void setUp() {
        redis.delete(redis.keys("iam:verification:*"));
        limiter = new RedisVerificationStartRateLimiter(redis, policy, metrics);
    }

    @ParameterizedTest
    @MethodSource("fullWindows")
    void refusesUntilTheOldestStartLeavesAFullWindow(
            String limit, String key, List<Duration> startedAgo, Duration expectedWait
    ) {
        seed(key, startedAgo);

        assertWait(acquire(), expectedWait);

        assertThat(metrics.get("iam.verification.rate.limit")
                .tags("outcome", "refused", "limit", limit).timer().count()).isEqualTo(1);
    }

    static Stream<Arguments> fullWindows() {
        return Stream.of(
                argumentSet("resend cooldown", "resend", EMAIL_KEY, every(Duration.ofSeconds(10), 1),
                        Duration.ofSeconds(50)),
                argumentSet("email", "email", EMAIL_KEY, every(Duration.ofMinutes(4), 3), Duration.ofMinutes(3)),
                argumentSet("visitor", "visitor", VISITOR_KEY, every(Duration.ofMinutes(5), 10),
                        Duration.ofMinutes(10)),
                argumentSet("visitor in a day", "visitor_daily", VISITOR_KEY, every(Duration.ofHours(1), 20),
                        Duration.ofHours(4)),
                argumentSet("total", "total", TOTAL_KEY, every(Duration.ofMinutes(14), 100), Duration.ofMinutes(40))
        );
    }

    @Test
    void reportsTheLongestWaitWhenSeveralLimitsRefuse() {
        seed(EMAIL_KEY, every(Duration.ofSeconds(10), 1));
        seed(VISITOR_KEY, every(Duration.ofMinutes(5), 10));

        assertWait(acquire(), Duration.ofMinutes(10));
    }

    @Test
    void countsAnAllowedStartAgainstEveryLimitAndForgetsOldOnes() {
        seed(EMAIL_KEY, List.of(Duration.ofMinutes(1), Duration.ofMinutes(16)));
        seed(VISITOR_KEY, List.of(Duration.ofHours(23), Duration.ofHours(25)));

        assertThat(acquire()).isEmpty();

        assertThat(redis.opsForZSet().zCard(EMAIL_KEY)).isEqualTo(2);
        assertThat(redis.opsForZSet().zCard(VISITOR_KEY)).isEqualTo(2);
        assertThat(redis.opsForZSet().zCard(TOTAL_KEY)).isEqualTo(1);
        assertThat(redis.getExpire(EMAIL_KEY)).isBetween(890L, 900L);
        assertThat(redis.getExpire(VISITOR_KEY)).isBetween(86_390L, 86_400L);
        assertThat(redis.getExpire(TOTAL_KEY)).isBetween(86_390L, 86_400L);
    }

    @Test
    void aRefusedStartIsNotCounted() {
        assertThat(acquire()).isEmpty();
        assertThat(acquire()).isPresent();
        assertThat(acquire()).isPresent();

        for (String key : List.of(EMAIL_KEY, VISITOR_KEY, TOTAL_KEY)) {
            assertThat(redis.opsForZSet().zCard(key)).as(key).isEqualTo(1);
        }
    }

    @Test
    void skipsTheVisitorLimitsWhenTheVisitorIsUnknown() {
        assertThat(limiter.acquire(UUID.randomUUID(), EMAIL, null)).isEmpty();

        assertThat(redis.keys("iam:verification:*")).containsExactlyInAnyOrder(EMAIL_KEY, TOTAL_KEY);
    }

    @Test
    void simultaneousStartsCannotAllTakeTheLastPlace() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(20)) {
            List<Callable<Boolean>> starts = Collections.nCopies(20, () -> acquire().isEmpty());

            long allowed = 0;
            for (var start : executor.invokeAll(starts)) {
                allowed += start.get() ? 1 : 0;
            }

            assertThat(allowed).isEqualTo(1);
        }
    }

    @Test
    void warnsWhenMostOfTheTotalIsUsed(CapturedOutput output) {
        seed(TOTAL_KEY, every(Duration.ofMinutes(5), 78));
        limiter.acquire(UUID.randomUUID(), bytes(3), null);
        assertThat(output).doesNotContain("nearly used up");

        limiter.acquire(UUID.randomUUID(), bytes(4), null);
        assertThat(output).contains("nearly used up; sent=80; limit=100");
    }

    private Optional<Duration> acquire() {
        return limiter.acquire(UUID.randomUUID(), EMAIL, VISITOR);
    }

    private void seed(String key, List<Duration> startedAgo) {
        long now = redis.execute((RedisCallback<Long>) connection -> serverTime(connection.serverCommands()));
        for (Duration ago : startedAgo) {
            redis.opsForZSet().add(key, UUID.randomUUID().toString(), now - ago.toMillis());
        }
    }

    private static Long serverTime(RedisServerCommands commands) {
        return commands.time();
    }

    private static void assertWait(Optional<Duration> wait, Duration expected) {
        assertThat(wait).isPresent();
        assertThat(wait.get().toMillis()).isCloseTo(expected.toMillis(), within(5_000L));
    }

    /** The given number of starts: one each interval, the latest one interval ago. */
    private static List<Duration> every(Duration interval, int starts) {
        return IntStream.rangeClosed(1, starts).mapToObj(interval::multipliedBy).toList();
    }

    private static byte[] bytes(int value) {
        byte[] result = new byte[32];
        Arrays.fill(result, (byte) value);
        return result;
    }
}
