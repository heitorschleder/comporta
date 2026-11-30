package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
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
                // Every request waits for the limiter: keep this short (Lettuce's default is 60 s).
                .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(200)))
                .build());
        StatefulRedisConnection<String, String> connection = client.connect();
        RedisRateLimiter limiter = new RedisRateLimiter(connection, "orders-api", FailurePolicy.ALLOW);

        TokenBucket perApiKey = TokenBucket.of("create-order", 20, 10, Duration.ofSeconds(1));
        Decision decision = limiter.tryAcquire(perApiKey, apiKey);
        if (!decision.allowed()) {
            rejected = true; // answer 429 with Retry-After: decision.retryAfter()
        }
        // --- end ---

        assertThat(rejected).isFalse();
        assertThat(decision.remaining()).isEqualTo(19);
        connection.close();
        client.shutdown();
    }
}
