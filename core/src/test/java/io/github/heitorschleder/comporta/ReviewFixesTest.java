package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;

/** Findings from the final review: each test failed before its fix. */
class ReviewFixesTest {

    private StatefulRedisConnection<String, String> connection;
    private RedisRateLimiter limiter;

    @BeforeEach
    void setUp() {
        RedisTestSupport.flushAll();
        connection = RedisTestSupport.connect();
        limiter = new RedisRateLimiter(connection, "test", FailurePolicy.DENY);
    }

    @AfterEach
    void tearDown() {
        connection.close();
    }

    /** Redis accepts TCP but never answers (hung) before the first use: the handshake must not wait 60 s. */
    @Test
    void hungRedisBeforeFirstUseAnswersWithinTimeout() {
        try (GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)) {
            redis.start();
            RedisClient client = FailFastRedisClient.create(RedisTestSupport.url(redis), Duration.ofMillis(200));
            var docker = DockerClientFactory.instance().client();
            docker.pauseContainerCmd(redis.getContainerId()).exec();
            try {
                RedisRateLimiter lazy = new RedisRateLimiter(client, "test", FailurePolicy.ALLOW);
                long started = System.nanoTime();
                Decision decision = lazy.tryAcquire(TokenBucket.of("api", 5, 1, Duration.ofHours(1)), "k");
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
                assertThat(decision.degraded()).isTrue();
                assertThat(decision.allowed()).isTrue();
            } finally {
                docker.unpauseContainerCmd(redis.getContainerId()).exec();
                client.shutdown();
            }
        }
    }

    /** Relaxing a limit (here from 10 per 10 h to 2 per 2 h) must not keep clients blocked by the old setting. */
    @Test
    void shrinkingTokenBucketClampsStaleState() {
        limiter.tryAcquire(TokenBucket.of("api", 10, 1, Duration.ofHours(1)), "k", 10);
        Decision decision = limiter.tryAcquire(TokenBucket.of("api", 2, 1, Duration.ofHours(1)), "k");
        assertThat(decision.remaining()).isZero();
        assertThat(decision.retryAfter()).isLessThanOrEqualTo(Duration.ofHours(1));
        assertThat(decision.resetAfter()).isLessThanOrEqualTo(Duration.ofHours(2));
    }

    @Test
    void fasterRefillAppliesToExistingClients() {
        limiter.tryAcquire(TokenBucket.of("api", 5, 1, Duration.ofHours(1)), "k", 5);
        // Under the new settings the bucket is empty and refills one token every 100 ms, not one per hour.
        await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(20)).until(
                () -> limiter.tryAcquire(TokenBucket.of("api", 5, 10, Duration.ofSeconds(1)), "k").allowed());
    }

    @Test
    void loweringSlidingWindowLimitNeverReportsNegativeRemaining() {
        limiter.tryAcquire(SlidingWindow.of("otp", 5, Duration.ofHours(1)), "k", 5);
        Decision decision = limiter.tryAcquire(SlidingWindow.of("otp", 2, Duration.ofHours(1)), "k");
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.remaining()).isZero();
    }

    /** Switching a limit's algorithm but keeping its name must not hit WRONGTYPE on existing keys. */
    @Test
    void sameNameDifferentAlgorithmsDoNotCollide() {
        assertThat(limiter.tryAcquire(TokenBucket.of("x", 5, 1, Duration.ofHours(1)), "k").degraded()).isFalse();
        Decision window = limiter.tryAcquire(SlidingWindow.of("x", 5, Duration.ofHours(1)), "k");
        assertThat(window.degraded()).isFalse();
        assertThat(window.allowed()).isTrue();
    }
}
