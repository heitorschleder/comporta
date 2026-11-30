package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

/** A limiter built from a {@link RedisClient} must not need Redis to exist yet: the application starts anyway. */
class LazyConnectionTest {

    private static final TokenBucket LIMIT = TokenBucket.of("api", 5, 1, Duration.ofHours(1));

    @Test
    void startsWithoutRedisAndAppliesPolicy() throws IOException {
        RedisClient client = fastFailing("redis://127.0.0.1:" + freePort());
        try {
            RedisRateLimiter limiter = new RedisRateLimiter(client, "test", FailurePolicy.ALLOW);
            long started = System.nanoTime();
            Decision decision = limiter.tryAcquire(LIMIT, "k");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.degraded()).isTrue();
        } finally {
            client.shutdown();
        }
    }

    @Test
    void connectsOnFirstUse() {
        RedisTestSupport.flushAll();
        RedisClient client = fastFailing(RedisTestSupport.url(RedisTestSupport.REDIS));
        try {
            Decision decision = new RedisRateLimiter(client, "test", FailurePolicy.DENY).tryAcquire(LIMIT, "k");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.degraded()).isFalse();
            assertThat(decision.remaining()).isEqualTo(4);
        } finally {
            client.shutdown();
        }
    }

    @Test
    void connectsOnceRedisComesUp() throws IOException {
        int port = freePort();
        RedisClient client = fastFailing("redis://127.0.0.1:" + port);
        try (GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
                .withExposedPorts(6379)
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindPort(port), new ExposedPort(6379))))) {
            RedisRateLimiter limiter = new RedisRateLimiter(client, "test", FailurePolicy.ALLOW);
            assertThat(limiter.tryAcquire(LIMIT, "k").degraded()).isTrue();
            redis.start();
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100))
                    .until(() -> !limiter.tryAcquire(LIMIT, "k").degraded());
        } finally {
            client.shutdown();
        }
    }

    private static RedisClient fastFailing(String url) {
        RedisClient client = RedisClient.create(url);
        client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(200)).build())
                .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(200)))
                .build());
        return client;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
