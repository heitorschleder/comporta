package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.FailurePolicy;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code comporta.*} settings.
 *
 * @param enabled       turns the whole starter off when false
 * @param redis         where Redis is and how long a request may wait for it
 * @param keyPrefix     prepended to every Redis key
 * @param failurePolicy what requests get while Redis is unreachable
 * @param rules         HTTP rules, checked in order; the first match applies
 */
@ConfigurationProperties("comporta")
public record ComportaProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue Redis redis,
        @DefaultValue("comporta") String keyPrefix,
        @DefaultValue("allow") FailurePolicy failurePolicy,
        List<Rule> rules) {

    public ComportaProperties {
        rules = rules == null ? List.of() : List.copyOf(rules);
    }

    /**
     * @param url     Lettuce URI, e.g. {@code redis://localhost:6379} or {@code rediss://user:pass@host:6380}
     * @param timeout connect and command timeout; every limited request may wait this long when Redis hangs
     */
    public record Redis(
            @DefaultValue("redis://localhost:6379") String url, @DefaultValue("200ms") Duration timeout) {}

    /**
     * One limit applied to matching requests.
     *
     * @param name            the limit's name: Redis keys, headers, metrics
     * @param path            a Spring {@code PathPattern}, e.g. {@code /api/search/**}
     * @param methods         HTTP methods the rule applies to; empty means all. {@code GET} also covers
     *                        {@code HEAD}, which Spring MVC serves with the same handler
     * @param clientKeyHeader a header that identifies the client (e.g. {@code X-Api-Key}); without it, or when a
     *                        request lacks it, the client is its IP address
     * @param tokenBucket     set this or {@code slidingWindow}
     * @param slidingWindow   set this or {@code tokenBucket}
     */
    public record Rule(
            String name,
            String path,
            List<String> methods,
            String clientKeyHeader,
            TokenBucketSpec tokenBucket,
            SlidingWindowSpec slidingWindow) {

        public Rule {
            methods = methods == null ? List.of() : List.copyOf(methods);
        }
    }

    /** {@code capacity} permits at once, refilled at {@code refillTokens} per {@code refillPeriod}. */
    public record TokenBucketSpec(long capacity, long refillTokens, Duration refillPeriod) {}

    /** At most {@code limit} permits in any {@code window}. */
    public record SlidingWindowSpec(long limit, Duration window) {}
}
