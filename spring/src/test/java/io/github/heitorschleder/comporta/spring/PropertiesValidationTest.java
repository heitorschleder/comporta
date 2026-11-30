package io.github.heitorschleder.comporta.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.heitorschleder.comporta.RedisRateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class PropertiesValidationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ComportaAutoConfiguration.class))
            .withPropertyValues("comporta.redis.url=redis://127.0.0.1:1");

    @Test
    void bothAlgorithmsFailStartup() {
        runner.withPropertyValues(
                        "comporta.rules[0].name=search", "comporta.rules[0].path=/api/**",
                        "comporta.rules[0].token-bucket.capacity=3", "comporta.rules[0].token-bucket.refill-tokens=1",
                        "comporta.rules[0].token-bucket.refill-period=1s",
                        "comporta.rules[0].sliding-window.limit=3", "comporta.rules[0].sliding-window.window=1s")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("comporta.rules[0] (search)")
                        .hasMessageContaining("exactly one of token-bucket or sliding-window"));
    }

    @Test
    void neitherAlgorithmFailsStartup() {
        runner.withPropertyValues("comporta.rules[0].name=search", "comporta.rules[0].path=/api/**")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("exactly one of token-bucket or sliding-window"));
    }

    @Test
    void duplicateNamesFailStartup() {
        runner.withPropertyValues(
                        "comporta.rules[0].name=search", "comporta.rules[0].path=/a",
                        "comporta.rules[0].sliding-window.limit=3", "comporta.rules[0].sliding-window.window=1s",
                        "comporta.rules[1].name=search", "comporta.rules[1].path=/b",
                        "comporta.rules[1].sliding-window.limit=3", "comporta.rules[1].sliding-window.window=1s")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("comporta.rules[1] (search)")
                        .hasMessageContaining("duplicate name"));
    }

    @Test
    void invalidLimitNamesTheRule() {
        runner.withPropertyValues("comporta.rules[0].name=search", "comporta.rules[0].path=/a",
                        "comporta.rules[0].sliding-window.limit=0", "comporta.rules[0].sliding-window.window=1s")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("comporta.rules[0] (search)")
                        .hasMessageContaining("limit must be at least 1"));
    }

    @Test
    void missingPathFailsStartup() {
        runner.withPropertyValues("comporta.rules[0].name=search",
                        "comporta.rules[0].sliding-window.limit=3", "comporta.rules[0].sliding-window.window=1s")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("comporta.rules[0] (search)")
                        .hasMessageContaining("path is required"));
    }

    @Test
    void noRulesMeansNoFilterButALimiter() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(RedisRateLimiter.class);
            assertThat(context).doesNotHaveBean(RateLimitFilter.class);
        });
    }

    @Test
    void disabledMeansNothing() {
        runner.withPropertyValues("comporta.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(RedisRateLimiter.class));
    }
}
