package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;

import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenBucketTest {

    private StatefulRedisConnection<String, String> connection;
    private RedisRateLimiter limiter;

    @BeforeEach
    void setUp() {
        RedisTestSupport.flushAll();
        connection = RedisTestSupport.connect();
        limiter = new RedisRateLimiter(connection, "test", FailurePolicy.ALLOW);
    }

    @AfterEach
    void tearDown() {
        connection.close();
    }

    @Test
    void burstUpToCapacityThenDenied() {
        TokenBucket limit = TokenBucket.of("api", 5, 1, Duration.ofHours(1));
        for (long expectedRemaining = 4; expectedRemaining >= 0; expectedRemaining--) {
            Decision decision = limiter.tryAcquire(limit, "client-1");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.remaining()).isEqualTo(expectedRemaining);
            assertThat(decision.limit()).isEqualTo(5);
            assertThat(decision.retryAfter()).isEqualTo(Duration.ZERO);
        }
        Decision denied = limiter.tryAcquire(limit, "client-1");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.remaining()).isZero();
        assertThat(denied.degraded()).isFalse();
        assertThat(denied.retryAfter()).isGreaterThan(Duration.ofMinutes(59)).isLessThanOrEqualTo(Duration.ofHours(1));
        assertThat(denied.resetAfter()).isGreaterThan(Duration.ofHours(4)).isLessThanOrEqualTo(Duration.ofHours(5));
    }

    @Test
    void refillsOverTime() {
        TokenBucket limit = TokenBucket.of("api", 2, 1, Duration.ofMillis(200));
        assertThat(limiter.tryAcquire(limit, "k").allowed()).isTrue();
        assertThat(limiter.tryAcquire(limit, "k").allowed()).isTrue();
        assertThat(limiter.tryAcquire(limit, "k").allowed()).isFalse();
        await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(20))
                .until(() -> limiter.tryAcquire(limit, "k").allowed());
    }

    @Test
    void multiplePermits() {
        TokenBucket limit = TokenBucket.of("api", 10, 1, Duration.ofHours(1));
        Decision first = limiter.tryAcquire(limit, "k", 7);
        assertThat(first.allowed()).isTrue();
        assertThat(first.remaining()).isEqualTo(3);
        Decision second = limiter.tryAcquire(limit, "k", 4);
        assertThat(second.allowed()).isFalse();
        assertThat(second.remaining()).isEqualTo(3);
        assertThatIllegalArgumentException().isThrownBy(() -> limiter.tryAcquire(limit, "k", 11));
        assertThatIllegalArgumentException().isThrownBy(() -> limiter.tryAcquire(limit, "k", 0));
    }

    @Test
    void keysAndLimitNamesAreIndependent() {
        TokenBucket search = TokenBucket.of("search", 1, 1, Duration.ofHours(1));
        TokenBucket checkout = TokenBucket.of("checkout", 1, 1, Duration.ofHours(1));
        assertThat(limiter.tryAcquire(search, "a").allowed()).isTrue();
        assertThat(limiter.tryAcquire(search, "a").allowed()).isFalse();
        assertThat(limiter.tryAcquire(search, "b").allowed()).isTrue();
        assertThat(limiter.tryAcquire(checkout, "a").allowed()).isTrue();
    }

    @Test
    void keyExpiresWhenBucketWouldBeFull() {
        limiter.tryAcquire(TokenBucket.of("api", 10, 10, Duration.ofSeconds(1)), "k");
        List<String> keys = connection.sync().keys("*");
        assertThat(keys).containsExactly("test:{api:k}");
        assertThat(connection.sync().pttl(keys.get(0))).isBetween(1L, 1000L);
    }

    @Test
    void parallelInstancesNeverExceedCapacity() throws Exception {
        TokenBucket limit = TokenBucket.of("api", 50, 1, Duration.ofHours(1));
        List<StatefulRedisConnection<String, String>> instances = new ArrayList<>();
        List<RedisRateLimiter> limiters = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            instances.add(RedisTestSupport.connect());
            limiters.add(new RedisRateLimiter(instances.get(i), "test", FailurePolicy.ALLOW));
        }
        try (var pool = Executors.newFixedThreadPool(32)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                RedisRateLimiter instance = limiters.get(i % limiters.size());
                tasks.add(() -> instance.tryAcquire(limit, "shared").allowed());
            }
            long allowed = 0;
            for (Future<Boolean> result : pool.invokeAll(tasks)) {
                if (result.get()) {
                    allowed++;
                }
            }
            assertThat(allowed).isEqualTo(50);
        } finally {
            instances.forEach(StatefulRedisConnection::close);
        }
    }

    @Test
    void survivesScriptFlush() {
        TokenBucket limit = TokenBucket.of("api", 5, 1, Duration.ofHours(1));
        assertThat(limiter.tryAcquire(limit, "k").allowed()).isTrue();
        connection.sync().scriptFlush();
        Decision after = limiter.tryAcquire(limit, "k");
        assertThat(after.allowed()).isTrue();
        assertThat(after.degraded()).isFalse();
        assertThat(after.remaining()).isEqualTo(3);
    }
}
