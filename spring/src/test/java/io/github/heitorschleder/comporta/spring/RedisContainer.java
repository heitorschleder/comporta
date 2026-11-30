package io.github.heitorschleder.comporta.spring;

import io.lettuce.core.RedisClient;
import java.util.List;
import org.testcontainers.containers.GenericContainer;

/** One Redis container shared by the starter's tests. */
final class RedisContainer {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        REDIS.start();
    }

    private RedisContainer() {}

    static String url() {
        return "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379);
    }

    static void flushAll() {
        RedisClient client = RedisClient.create(url());
        try (var connection = client.connect()) {
            connection.sync().flushall();
        } finally {
            client.shutdown();
        }
    }

    static List<String> keys() {
        RedisClient client = RedisClient.create(url());
        try (var connection = client.connect()) {
            return connection.sync().keys("*");
        } finally {
            client.shutdown();
        }
    }
}
