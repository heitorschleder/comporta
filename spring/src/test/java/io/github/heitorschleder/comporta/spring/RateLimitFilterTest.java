package io.github.heitorschleder.comporta.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.heitorschleder.comporta.spring.app.TestApplication;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = TestApplication.class, properties = {
    "comporta.rules[0].name=search",
    "comporta.rules[0].path=/api/search/**",
    "comporta.rules[0].methods=GET",
    "comporta.rules[0].client-key-header=X-Api-Key",
    "comporta.rules[0].token-bucket.capacity=3",
    "comporta.rules[0].token-bucket.refill-tokens=1",
    "comporta.rules[0].token-bucket.refill-period=1h",
    "comporta.rules[1].name=orders",
    "comporta.rules[1].path=/api/orders",
    "comporta.rules[1].methods=POST",
    "comporta.rules[1].sliding-window.limit=2",
    "comporta.rules[1].sliding-window.window=1h"
})
@AutoConfigureMockMvc
class RateLimitFilterTest {

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("comporta.redis.url", RedisContainer::url);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void flush() {
        RedisContainer.flushAll();
    }

    @Test
    void matchedRouteGetsHeaders() throws Exception {
        mvc.perform(get("/api/search/products").header("X-Api-Key", "a"))
                .andExpect(status().isOk())
                .andExpect(content().string("results"))
                .andExpect(header().string("RateLimit-Limit", "3"))
                .andExpect(header().string("RateLimit-Remaining", "2"))
                .andExpect(header().string("RateLimit-Reset", "3600"))
                .andExpect(header().doesNotExist("Retry-After"));
    }

    @Test
    void exceedingReturns429Problem() throws Exception {
        double allowedBefore = count("allowed");
        double deniedBefore = count("denied");
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/search/products").header("X-Api-Key", "a")).andExpect(status().isOk());
        }
        mvc.perform(get("/api/search/products").header("X-Api-Key", "a"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Retry-After", "3600"))
                .andExpect(header().string("RateLimit-Remaining", "0"))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Too Many Requests"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.detail").value("Rate limit 'search' exceeded. Retry in 3600 s."));
        assertThat(count("allowed") - allowedBefore).isEqualTo(3);
        assertThat(count("denied") - deniedBefore).isEqualTo(1);
    }

    @Test
    void unmatchedRouteHasNoHeaders() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(header().doesNotExist("RateLimit-Limit"));
    }

    @Test
    void methodFilterApplies() throws Exception {
        mvc.perform(post("/api/orders")).andExpect(status().isOk()).andExpect(header().string("RateLimit-Limit", "2"));
        mvc.perform(get("/api/orders")).andExpect(header().doesNotExist("RateLimit-Limit"));
        mvc.perform(post("/api/search/products")).andExpect(header().doesNotExist("RateLimit-Limit"));
    }

    @Test
    void headSharesTheBudgetOfAGetRule() throws Exception {
        // Spring MVC answers HEAD with the @GetMapping handler, so the work is the same and must be limited.
        mvc.perform(head("/api/search/products").header("X-Api-Key", "a"))
                .andExpect(status().isOk())
                .andExpect(header().string("RateLimit-Remaining", "2"));
        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/search/products").header("X-Api-Key", "a")).andExpect(status().isOk());
        }
        mvc.perform(head("/api/search/products").header("X-Api-Key", "a")).andExpect(status().isTooManyRequests());
        mvc.perform(head("/api/orders")).andExpect(header().doesNotExist("RateLimit-Limit"));
    }

    @Test
    void separateApiKeysHaveSeparateBudgets() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/search/products").header("X-Api-Key", "a")).andExpect(status().isOk());
        }
        mvc.perform(get("/api/search/products").header("X-Api-Key", "a")).andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/search/products").header("X-Api-Key", "b"))
                .andExpect(status().isOk())
                .andExpect(header().string("RateLimit-Remaining", "2"));
    }

    @Test
    void missingHeaderFallsBackToIp() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/search/products").with(r -> remote(r, "10.0.0.1"))).andExpect(status().isOk());
        }
        mvc.perform(get("/api/search/products").with(r -> remote(r, "10.0.0.1"))).andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/search/products").with(r -> remote(r, "10.0.0.2"))).andExpect(status().isOk());
        assertThat(RedisContainer.keys()).contains("comporta:{tb:search:ip:10.0.0.1}");
    }

    @Test
    void headerValueIsHashedInRedisKey() throws Exception {
        mvc.perform(get("/api/search/products").header("X-Api-Key", "sk_live_secret")).andExpect(status().isOk());
        assertThat(RedisContainer.keys()).hasSize(1).allSatisfy(key -> {
            assertThat(key).doesNotContain("sk_live_secret");
            assertThat(key).matches("comporta:\\{tb:search:h:[0-9a-f]{64}}");
        });
    }

    @Test
    void forwardedForHeaderIsIgnored() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/search/products").header("X-Forwarded-For", "203.0.113." + i))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/api/search/products").header("X-Forwarded-For", "203.0.113.99"))
                .andExpect(status().isTooManyRequests());
    }

    private double count(String outcome) {
        return meters.counter("comporta.decisions", "rule", "search", "outcome", outcome).count();
    }

    private static org.springframework.mock.web.MockHttpServletRequest remote(
            org.springframework.mock.web.MockHttpServletRequest request, String address) {
        request.setRemoteAddr(address);
        return request;
    }
}
