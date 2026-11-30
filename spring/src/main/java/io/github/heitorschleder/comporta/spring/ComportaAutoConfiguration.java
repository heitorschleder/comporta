package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.RedisRateLimiter;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * A {@link RedisRateLimiter} for programmatic limits, plus a servlet filter when {@code comporta.rules} are set.
 * The Lettuce client is the starter's own, with fail-fast settings, separate from any Spring Data Redis setup.
 */
@AutoConfiguration(afterName = "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration")
@ConditionalOnClass(RedisClient.class)
@ConditionalOnProperty(prefix = "comporta", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ComportaProperties.class)
public class ComportaAutoConfiguration {

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "comportaRedisClient")
    RedisClient comportaRedisClient(ComportaProperties properties) {
        RedisClient client = RedisClient.create(properties.redis().url());
        client.setOptions(ClientOptions.builder()
                // While Redis is down, fail at once instead of queueing commands until it reconnects.
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(properties.redis().timeout()).build())
                .timeoutOptions(TimeoutOptions.enabled(properties.redis().timeout()))
                .build());
        return client;
    }

    @Bean
    @ConditionalOnMissingBean
    RedisRateLimiter redisRateLimiter(
            @Qualifier("comportaRedisClient") RedisClient client, ComportaProperties properties) {
        return new RedisRateLimiter(client, properties.keyPrefix(), properties.failurePolicy());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(OncePerRequestFilter.class)
    @Conditional(OnRulesCondition.class)
    static class WebConfiguration {

        @Bean
        RateLimitFilter rateLimitFilter(RedisRateLimiter limiter, ComportaProperties properties,
                ObjectProvider<DecisionListener> listeners) {
            return new RateLimitFilter(limiter, RateLimitRule.compile(properties.rules()),
                    listeners.orderedStream().toList());
        }

        /** Early in the chain, so refused requests cost no authentication or body parsing. */
        @Bean
        FilterRegistrationBean<RateLimitFilter> comportaFilterRegistration(RateLimitFilter filter) {
            FilterRegistrationBean<RateLimitFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
            return registration;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        DecisionListener comportaMetrics(MeterRegistry registry) {
            return new MicrometerDecisionListener(registry);
        }
    }
}
