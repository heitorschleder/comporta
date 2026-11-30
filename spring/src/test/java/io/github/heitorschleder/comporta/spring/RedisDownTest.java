package io.github.heitorschleder.comporta.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.heitorschleder.comporta.spring.app.TestApplication;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Redis URL points at a port nothing listens on; the application still starts. */
class RedisDownTest {

    static final String CLOSED_PORT = "comporta.redis.url=redis://127.0.0.1:1";

    @Nested
    @SpringBootTest(classes = TestApplication.class, properties = {CLOSED_PORT,
        "comporta.rules[0].name=search", "comporta.rules[0].path=/api/search/**",
        "comporta.rules[0].token-bucket.capacity=3", "comporta.rules[0].token-bucket.refill-tokens=1",
        "comporta.rules[0].token-bucket.refill-period=1h"})
    @AutoConfigureMockMvc
    class FailOpen {

        @Autowired
        MockMvc mvc;

        @Autowired
        MeterRegistry meters;

        @Test
        void redisDownFailOpen() throws Exception {
            for (int i = 0; i < 5; i++) {
                mvc.perform(get("/api/search/products"))
                        .andExpect(status().isOk())
                        .andExpect(content().string("results"))
                        // No budget is known, so no RateLimit headers are invented.
                        .andExpect(header().doesNotExist("RateLimit-Remaining"));
            }
            assertThat(meters.counter("comporta.decisions", "rule", "search", "outcome", "degraded").count())
                    .isEqualTo(5);
        }
    }

    @Nested
    @SpringBootTest(classes = TestApplication.class, properties = {CLOSED_PORT, "comporta.failure-policy=deny",
        "comporta.rules[0].name=search", "comporta.rules[0].path=/api/search/**",
        "comporta.rules[0].token-bucket.capacity=3", "comporta.rules[0].token-bucket.refill-tokens=1",
        "comporta.rules[0].token-bucket.refill-period=1h"})
    @AutoConfigureMockMvc
    class FailClosed {

        @Autowired
        MockMvc mvc;

        @Test
        void redisDownFailClosedReturns503() throws Exception {
            mvc.perform(get("/api/search/products"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(jsonPath("$.title").value("Service Unavailable"))
                    .andExpect(jsonPath("$.status").value(503))
                    .andExpect(jsonPath("$.detail").value("Rate limiter unavailable."));
            mvc.perform(get("/health")).andExpect(status().isOk());
        }
    }
}
