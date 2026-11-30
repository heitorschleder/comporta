package io.github.heitorschleder.comporta;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisException;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rate limits shared by every instance that talks to the same Redis.
 *
 * <p>Each decision is one Lua script run atomically by Redis with Redis's own clock, so concurrent instances cannot
 * both take the last permit, and clock drift between application hosts does not matter. Thread-safe: share one
 * instance (and one Lettuce connection) across the application.
 */
public final class RedisRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private static final long WARN_EVERY_NANOS = Duration.ofSeconds(10).toNanos();

    private static final LuaScript TOKEN_BUCKET = new LuaScript("token-bucket.lua");
    private static final LuaScript SLIDING_WINDOW = new LuaScript("sliding-window.lua");

    private final RedisConnection redis;
    private final String keyPrefix;
    private final FailurePolicy failurePolicy;
    private final AtomicLong lastWarning = new AtomicLong(System.nanoTime() - WARN_EVERY_NANOS);

    /**
     * Uses a connection the caller opened (and closes).
     *
     * @param connection    a Lettuce connection; set a short command timeout on its client, since every request
     *                      waits for it
     * @param keyPrefix     prepended to every Redis key, e.g. the application name
     * @param failurePolicy what to answer when Redis cannot be reached
     */
    public RedisRateLimiter(
            StatefulRedisConnection<String, String> connection, String keyPrefix, FailurePolicy failurePolicy) {
        this(new RedisConnection(Objects.requireNonNull(connection, "connection")), keyPrefix, failurePolicy);
    }

    /**
     * Opens its connection on first use, so the application starts even while Redis is down (decisions are
     * degraded until it is up; a failed attempt is retried after a second). Shutting the client down closes it.
     *
     * @param client        a Lettuce client; set short connect and command timeouts on it
     * @param keyPrefix     prepended to every Redis key, e.g. the application name
     * @param failurePolicy what to answer when Redis cannot be reached
     */
    public RedisRateLimiter(RedisClient client, String keyPrefix, FailurePolicy failurePolicy) {
        this(new RedisConnection(Objects.requireNonNull(client, "client")), keyPrefix, failurePolicy);
    }

    private RedisRateLimiter(RedisConnection redis, String keyPrefix, FailurePolicy failurePolicy) {
        this.redis = redis;
        this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
        this.failurePolicy = Objects.requireNonNull(failurePolicy, "failurePolicy");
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
        List<Long> result;
        try {
            result = switch (limit) {
                case TokenBucket bucket -> TOKEN_BUCKET.run(redis.commands(), key,
                        Long.toString(bucket.emissionIntervalMicros()), Long.toString(bucket.capacity()),
                        Integer.toString(permits));
                case SlidingWindow window -> SLIDING_WINDOW.run(redis.commands(), key,
                        Long.toString(window.window().toNanos() / 1000), Long.toString(window.limit()),
                        Integer.toString(permits), UUID.randomUUID().toString());
            };
        } catch (RedisException e) {
            return degraded(limit, e);
        }
        return new Decision(result.get(0) == 1, limit.capacity(), result.get(1),
                micros(result.get(2)), micros(result.get(3)), false);
    }

    /**
     * Redis timed out, is unreachable, or refused the command: the failure policy decides. A denial asks the
     * client to retry in one second, since there is no budget to compute a real wait from.
     */
    private Decision degraded(Limit limit, RedisException cause) {
        warnAtMostEvery10Seconds(limit, cause);
        boolean allow = failurePolicy == FailurePolicy.ALLOW;
        return new Decision(allow, limit.capacity(), allow ? limit.capacity() : 0,
                allow ? Duration.ZERO : Duration.ofSeconds(1), Duration.ZERO, true);
    }

    /** During an outage every request fails the same way; one line every 10 s is enough. */
    private void warnAtMostEvery10Seconds(Limit limit, RedisException cause) {
        long now = System.nanoTime();
        long last = lastWarning.get();
        if (now - last >= WARN_EVERY_NANOS && lastWarning.compareAndSet(last, now)) {
            String problem = cause instanceof RedisCommandExecutionException
                    ? "Redis rejected the rate limit script" : "Rate limiter could not reach Redis";
            log.warn("{} (limit '{}'); applying failure policy {}: {}",
                    problem, limit.name(), failurePolicy, cause.toString());
        }
    }

    /**
     * {@code prefix:{tb|sw:name:client}}. The algorithm is part of the key, so switching a limit between token bucket
     * and sliding window under the same name never meets a key of the other type. The braces are a hash tag: every
     * key a script touches is in one slot.
     */
    private String key(Limit limit, String clientKey) {
        String algorithm = switch (limit) {
            case TokenBucket bucket -> "tb";
            case SlidingWindow window -> "sw";
        };
        return keyPrefix + ":{" + algorithm + ":" + limit.name() + ":" + clientKey + "}";
    }

    private static Duration micros(long value) {
        return Duration.ofNanos(Math.multiplyExact(value, 1000L));
    }
}
