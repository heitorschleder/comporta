package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;

/** Uses its own Redis container, since these tests pause and stop it. */
class FailurePolicyTest {

    private static final TokenBucket LIMIT = TokenBucket.of("api", 1, 1, Duration.ofHours(1));

    private GenericContainer<?> redis;
    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;

    @BeforeEach
    void setUp() {
        redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
        redis.start();
        client = RedisClient.create(RedisTestSupport.url(redis));
        client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(200)))
                .build());
        connection = client.connect();
    }

    @AfterEach
    void tearDown() {
        connection.close();
        client.shutdown();
        redis.stop();
    }

    @Test
    void pausedRedisAppliesPolicyWithinTimeout() {
        RedisRateLimiter allowing = new RedisRateLimiter(connection, "test", FailurePolicy.ALLOW);
        RedisRateLimiter denying = new RedisRateLimiter(connection, "test", FailurePolicy.DENY);
        var docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            long started = System.nanoTime();
            Decision allowed = allowing.tryAcquire(LIMIT, "k");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
            assertThat(allowed.allowed()).isTrue();
            assertThat(allowed.degraded()).isTrue();

            Decision denied = denying.tryAcquire(LIMIT, "k");
            assertThat(denied.allowed()).isFalse();
            assertThat(denied.degraded()).isTrue();
            assertThat(denied.retryAfter()).isEqualTo(Duration.ofSeconds(1));
        } finally {
            docker.unpauseContainerCmd(redis.getContainerId()).exec();
        }
        Decision recovered = allowing.tryAcquire(LIMIT, "fresh");
        assertThat(recovered.degraded()).isFalse();
        assertThat(recovered.allowed()).isTrue();
        assertThat(allowing.tryAcquire(LIMIT, "fresh").allowed()).isFalse();
    }

    @Test
    void refusedConnectionAppliesPolicy() {
        RedisRateLimiter allowing = new RedisRateLimiter(connection, "test", FailurePolicy.ALLOW);
        RedisRateLimiter denying = new RedisRateLimiter(connection, "test", FailurePolicy.DENY);
        redis.stop();

        long started = System.nanoTime();
        Decision allowed = allowing.tryAcquire(LIMIT, "k");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.degraded()).isTrue();
        assertThat(denying.tryAcquire(LIMIT, "k").allowed()).isFalse();
    }
}
