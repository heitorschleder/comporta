package io.github.heitorschleder.comporta;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisException;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Commands for the limiter: either from a connection the caller opened, or from one opened lazily from a
 * {@link RedisClient}, so an application can start while Redis is down.
 */
final class RedisConnection {

    private static final long RETRY_NANOS = Duration.ofSeconds(1).toNanos();

    private final RedisClient client;
    private final ReentrantLock connecting = new ReentrantLock();
    private volatile RedisCommands<String, String> commands;
    private long nextAttempt;

    RedisConnection(StatefulRedisConnection<String, String> connection) {
        this.client = null;
        this.commands = connection.sync();
    }

    RedisConnection(RedisClient client) {
        this.client = client;
        this.nextAttempt = System.nanoTime();
    }

    /**
     * The connected commands.
     *
     * @throws RedisException when not connected yet and this call cannot connect: another thread is connecting, the
     *                        last attempt failed less than a second ago, or this attempt fails. Callers never wait
     *                        for someone else's connection attempt.
     */
    RedisCommands<String, String> commands() {
        RedisCommands<String, String> current = commands;
        if (current != null) {
            return current;
        }
        if (!connecting.tryLock()) {
            throw new RedisConnectionException("Not connected to Redis yet; another thread is connecting");
        }
        try {
            if (commands != null) {
                return commands;
            }
            if (System.nanoTime() - nextAttempt < 0) {
                throw new RedisConnectionException("Not connected to Redis; the last attempt failed under 1 s ago");
            }
            try {
                StatefulRedisConnection<String, String> connection = client.connect();
                commands = connection.sync();
                return commands;
            } catch (RedisException e) {
                nextAttempt = System.nanoTime() + RETRY_NANOS;
                throw e;
            }
        } finally {
            connecting.unlock();
        }
    }
}
