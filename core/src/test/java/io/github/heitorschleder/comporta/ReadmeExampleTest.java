package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.RedisClient;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The standalone example from the README, kept compiling and working. */
class ReadmeExampleTest {

    @Test
    void readmeStandaloneExample() {
        RedisTestSupport.flushAll();
        String redisUrl = RedisTestSupport.url(RedisTestSupport.REDIS);
        String apiKey = "key-123";
        boolean rejected = false;

        // --- README: standalone ---
        // Every request waits for the limiter: one 200 ms bound on connect, handshake and commands, and no
        // queueing while Redis is down.
        RedisClient client = FailFastRedisClient.create(redisUrl, Duration.ofMillis(200));
        // Connects on first use, so the service starts even while Redis is down.
        RedisRateLimiter limiter = new RedisRateLimiter(client, "orders-api", FailurePolicy.ALLOW);

        TokenBucket perApiKey = TokenBucket.of("create-order", 20, 10, Duration.ofSeconds(1));
        Decision decision = limiter.tryAcquire(perApiKey, apiKey);
        if (!decision.allowed()) {
            rejected = true; // answer 429 with Retry-After: decision.retryAfter()
        }
        // --- end ---

        assertThat(rejected).isFalse();
        assertThat(decision.remaining()).isEqualTo(19);
        client.shutdown();
    }
}
