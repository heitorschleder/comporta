package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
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
        RedisClient client = RedisClient.create(redisUrl);
        client.setOptions(ClientOptions.builder()
                // Fail fast while Redis is down instead of queueing commands until it is back.
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                // Every request waits for the limiter: keep these short (Lettuce's defaults are 10 s and 60 s).
                .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(200)).build())
                .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(200)))
                .build());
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
