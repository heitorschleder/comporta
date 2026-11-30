package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SlidingWindowTest {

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
    void allowsLimitPerWindow() {
        SlidingWindow limit = SlidingWindow.of("otp", 3, Duration.ofMillis(500));
        for (long expectedRemaining = 2; expectedRemaining >= 0; expectedRemaining--) {
            Decision decision = limiter.tryAcquire(limit, "phone");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.remaining()).isEqualTo(expectedRemaining);
            assertThat(decision.resetAfter()).isPositive().isLessThanOrEqualTo(Duration.ofMillis(500));
        }
        Decision denied = limiter.tryAcquire(limit, "phone");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.remaining()).isZero();
        assertThat(denied.retryAfter()).isPositive().isLessThanOrEqualTo(Duration.ofMillis(500));
    }

    @Test
    void allowsAgainAfterWindow() {
        SlidingWindow limit = SlidingWindow.of("otp", 1, Duration.ofMillis(300));
        assertThat(limiter.tryAcquire(limit, "phone").allowed()).isTrue();
        assertThat(limiter.tryAcquire(limit, "phone").allowed()).isFalse();
        await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(20))
                .until(() -> limiter.tryAcquire(limit, "phone").allowed());
    }

    @Test
    void multiplePermitsUseOldestNeeded() throws InterruptedException {
        SlidingWindow limit = SlidingWindow.of("batch", 4, Duration.ofSeconds(2));
        assertThat(limiter.tryAcquire(limit, "k", 1).allowed()).isTrue();
        Thread.sleep(300);
        assertThat(limiter.tryAcquire(limit, "k", 3).allowed()).isTrue();
        // Two more permits need the two oldest entries gone: the 3-permit batch, not just the first single one.
        Decision denied = limiter.tryAcquire(limit, "k", 2);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfter()).isGreaterThan(Duration.ofMillis(1800));
        Decision single = limiter.tryAcquire(limit, "k", 1);
        assertThat(single.retryAfter()).isLessThanOrEqualTo(Duration.ofMillis(1700));
    }

    @Test
    void deniedRequestsDoNotCount() {
        SlidingWindow limit = SlidingWindow.of("otp", 3, Duration.ofMillis(300));
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire(limit, "phone");
        }
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire(limit, "phone").allowed()).isFalse();
        }
        await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(20))
                .until(() -> limiter.tryAcquire(limit, "phone").allowed());
        assertThat(limiter.tryAcquire(limit, "phone").allowed()).isTrue();
        assertThat(limiter.tryAcquire(limit, "phone").allowed()).isTrue();
        assertThat(limiter.tryAcquire(limit, "phone").allowed()).isFalse();
    }

    @Test
    void parallelInstancesNeverExceedLimit() throws Exception {
        SlidingWindow limit = SlidingWindow.of("otp", 50, Duration.ofHours(1));
        assertThat(RedisTestSupport.allowedAcrossInstances(4, 200, l -> l.tryAcquire(limit, "shared"))).isEqualTo(50);
    }

    @Test
    void keyExpiresAfterWindow() {
        limiter.tryAcquire(SlidingWindow.of("otp", 3, Duration.ofSeconds(1)), "phone");
        assertThat(connection.sync().keys("*")).containsExactly("test:{sw:otp:phone}");
        assertThat(connection.sync().pttl("test:{sw:otp:phone}")).isBetween(1L, 1000L);
    }
}
