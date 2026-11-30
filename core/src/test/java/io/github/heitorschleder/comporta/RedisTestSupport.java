package io.github.heitorschleder.comporta;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.testcontainers.containers.GenericContainer;

/** One Redis container for the whole test run, shared by every test class. */
final class RedisTestSupport {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final RedisClient CLIENT;

    static {
        REDIS.start();
        CLIENT = RedisClient.create(url(REDIS));
    }

    private RedisTestSupport() {}

    static String url(GenericContainer<?> redis) {
        return "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
    }

    /** A new connection: each one stands for a separate application instance. */
    static StatefulRedisConnection<String, String> connect() {
        return CLIENT.connect();
    }

    static void flushAll() {
        try (var connection = connect()) {
            connection.sync().flushall();
        }
    }

    /**
     * Runs {@code attempts} calls on 32 threads, spread over {@code instances} limiters that each have their own
     * connection (as separate application instances would), and counts the allowed ones.
     */
    static long allowedAcrossInstances(int instances, int attempts, Function<RedisRateLimiter, Decision> call)
            throws Exception {
        List<StatefulRedisConnection<String, String>> connections = new ArrayList<>();
        List<RedisRateLimiter> limiters = new ArrayList<>();
        for (int i = 0; i < instances; i++) {
            connections.add(connect());
            limiters.add(new RedisRateLimiter(connections.get(i), "test", FailurePolicy.ALLOW));
        }
        try (var pool = Executors.newFixedThreadPool(32)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                RedisRateLimiter limiter = limiters.get(i % instances);
                tasks.add(() -> call.apply(limiter).allowed());
            }
            long allowed = 0;
            for (Future<Boolean> result : pool.invokeAll(tasks)) {
                if (result.get()) {
                    allowed++;
                }
            }
            return allowed;
        } finally {
            connections.forEach(StatefulRedisConnection::close);
        }
    }
}
