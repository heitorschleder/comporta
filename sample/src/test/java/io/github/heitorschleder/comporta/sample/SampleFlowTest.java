package io.github.heitorschleder.comporta.sample;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;

/** Two running instances of the sample on one Redis, over real HTTP. */
class SampleFlowTest {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static ConfigurableApplicationContext a;
    static ConfigurableApplicationContext b;

    @BeforeAll
    static void start() {
        REDIS.start();
        a = instance("a");
        b = instance("b");
    }

    @AfterAll
    static void stop() {
        a.close();
        b.close();
        REDIS.stop();
    }

    @BeforeEach
    void flush() throws Exception {
        REDIS.execInContainer("redis-cli", "FLUSHALL");
    }

    @Test
    void searchAllowsTenPerApiKeyThenRefuses() throws Exception {
        for (int i = 0; i < 10; i++) {
            HttpResponse<String> ok = search(a, "key-1", "rice");
            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(ok.body()).contains("\"instance\":\"a\"").contains("Rice");
        }
        HttpResponse<String> refused = search(a, "key-1", "rice");
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("Retry-After")).isPresent();
        assertThat(search(a, "key-2", "rice").statusCode()).isEqualTo(200);
    }

    @Test
    void instancesShareTheBudget() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(search(a, "key-1", "").statusCode()).isEqualTo(200);
        }
        for (int i = 0; i < 5; i++) {
            assertThat(search(b, "key-1", "").statusCode()).isEqualTo(200);
        }
        assertThat(search(b, "key-1", "").statusCode()).isEqualTo(429);
        assertThat(search(a, "key-1", "").statusCode()).isEqualTo(429);
    }

    @Test
    void threeVerificationCodesPerPhoneAcrossInstances() throws Exception {
        assertThat(code(a, "+5511987654321").statusCode()).isEqualTo(201);
        assertThat(code(b, "+5511987654321").statusCode()).isEqualTo(201);
        HttpResponse<String> third = code(a, "+5511987654321");
        assertThat(third.statusCode()).isEqualTo(201);
        assertThat(third.body()).contains("\"sandbox\":true").containsPattern("\"code\":\"\\d{6}\"");
        HttpResponse<String> fourth = code(b, "+5511987654321");
        assertThat(fourth.statusCode()).isEqualTo(429);
        assertThat(fourth.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(fourth.body()).contains("Too many verification codes for this phone");
        long retryAfter = Long.parseLong(fourth.headers().firstValue("Retry-After").orElseThrow());
        assertThat(retryAfter).isBetween(590L, 600L);
        assertThat(code(b, "+5511900000000").statusCode()).isEqualTo(201);
    }

    @Test
    void phoneIsValidated() throws Exception {
        assertThat(code(a, "12").statusCode()).isEqualTo(400);
    }

    @Test
    void phoneNumberNeverAppearsInRedis() throws Exception {
        code(a, "+5511987654321");
        String keys = REDIS.execInContainer("redis-cli", "KEYS", "*").getStdout();
        assertThat(keys).contains("verification-codes").doesNotContain("987654321");
    }

    private static ConfigurableApplicationContext instance(String name) {
        // Command-line arguments: they override application.yml (builder properties would not).
        return new SpringApplicationBuilder(SampleApplication.class)
                .run("--server.port=0", "--sample.instance-name=" + name,
                        "--comporta.redis.url=redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
    }

    private static URI uri(ConfigurableApplicationContext app, String path) {
        int port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
        return URI.create("http://localhost:" + port + path);
    }

    private static HttpResponse<String> search(ConfigurableApplicationContext app, String apiKey, String q)
            throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(app, "/api/search?q=" + q)).header("X-Api-Key", apiKey).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> code(ConfigurableApplicationContext app, String phone) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(app, "/api/verification-codes"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"phone\":\"" + phone + "\"}"))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
