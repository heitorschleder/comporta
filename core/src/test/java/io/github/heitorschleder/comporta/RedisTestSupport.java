package io.github.heitorschleder.comporta;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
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
}
