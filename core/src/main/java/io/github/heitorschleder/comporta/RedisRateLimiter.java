package io.github.heitorschleder.comporta;

import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Rate limits shared by every instance that talks to the same Redis.
 *
 * <p>Each decision is one Lua script run atomically by Redis with Redis's own clock, so concurrent instances cannot
 * both take the last permit, and clock drift between application hosts does not matter. Thread-safe: share one
 * instance (and one Lettuce connection) across the application.
 */
public final class RedisRateLimiter {

    private final RedisCommands<String, String> commands;
    private final String keyPrefix;
    private final FailurePolicy failurePolicy;
    private final LuaScript tokenBucket;
    private final LuaScript slidingWindow;

    /**
     * @param connection    a Lettuce connection; set a short command timeout on its client, since every request
     *                      waits for it
     * @param keyPrefix     prepended to every Redis key, e.g. the application name
     * @param failurePolicy what to answer when Redis cannot be reached
     */
    public RedisRateLimiter(
            StatefulRedisConnection<String, String> connection, String keyPrefix, FailurePolicy failurePolicy) {
        this.commands = Objects.requireNonNull(connection, "connection").sync();
        this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
        this.failurePolicy = Objects.requireNonNull(failurePolicy, "failurePolicy");
        this.tokenBucket = new LuaScript("token-bucket.lua", commands);
        this.slidingWindow = new LuaScript("sliding-window.lua", commands);
    }

    /** Takes one permit for {@code clientKey} under {@code limit}. */
    public Decision tryAcquire(Limit limit, String clientKey) {
        return tryAcquire(limit, clientKey, 1);
    }

    /**
     * Takes {@code permits} at once, or none.
     *
     * @throws IllegalArgumentException when {@code permits} is below 1 or above the limit's capacity (such a
     *                                  request could never be allowed)
     */
    public Decision tryAcquire(Limit limit, String clientKey, int permits) {
        Objects.requireNonNull(limit, "limit");
        Objects.requireNonNull(clientKey, "clientKey");
        if (permits < 1 || permits > limit.capacity()) {
            throw new IllegalArgumentException(
                    "permits must be between 1 and " + limit.capacity() + " for limit '" + limit.name() + "', got: "
                            + permits);
        }
        String key = key(limit, clientKey);
        List<Long> result = switch (limit) {
            case TokenBucket bucket -> tokenBucket.run(commands, key,
                    Long.toString(bucket.emissionIntervalMicros()), Long.toString(bucket.capacity()),
                    Integer.toString(permits));
            case SlidingWindow window -> slidingWindow.run(commands, key,
                    Long.toString(window.window().toNanos() / 1000), Long.toString(window.limit()),
                    Integer.toString(permits), UUID.randomUUID().toString());
        };
        return new Decision(result.get(0) == 1, limit.capacity(), result.get(1),
                micros(result.get(2)), micros(result.get(3)), false);
    }

    /** The hash tag ({@code {…}}) keeps each client's key in one slot, so the scripts also work on Redis Cluster. */
    private String key(Limit limit, String clientKey) {
        return keyPrefix + ":{" + limit.name() + ":" + clientKey + "}";
    }

    private static Duration micros(long value) {
        return Duration.ofNanos(Math.multiplyExact(value, 1000L));
    }
}
