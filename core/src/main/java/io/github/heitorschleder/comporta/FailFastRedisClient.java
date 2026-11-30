package io.github.heitorschleder.comporta;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import java.time.Duration;

/**
 * A Lettuce client set up for a rate limiter, where every request waits on Redis: one short timeout bounds the TCP
 * connect, the connection handshake and every command, and commands fail at once while disconnected instead of
 * queueing. Lettuce's defaults are 10 s to connect and 60 s for the handshake and commands.
 */
public final class FailFastRedisClient {

    private FailFastRedisClient() {}

    /**
     * @param url     a Lettuce URI, e.g. {@code redis://localhost:6379}
     * @param timeout the longest a request may wait on Redis, e.g. 200 ms
     */
    public static RedisClient create(String url, Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive, got: " + timeout);
        }
        RedisURI uri = RedisURI.create(url);
        // Bounds the HELLO/AUTH handshake on connect, which neither connectTimeout nor TimeoutOptions covers.
        uri.setTimeout(timeout);
        RedisClient client = RedisClient.create(uri);
        client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
                .timeoutOptions(TimeoutOptions.enabled(timeout))
                .build());
        return client;
    }
}
