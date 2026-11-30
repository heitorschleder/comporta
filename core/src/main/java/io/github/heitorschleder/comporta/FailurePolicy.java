package io.github.heitorschleder.comporta;

/** What {@link RedisRateLimiter} answers when Redis cannot be reached. */
public enum FailurePolicy {
    /** Let the request through: an outage of the limiter does not become an outage of the service. */
    ALLOW,
    /** Refuse the request: for limits that protect against abuse, where letting traffic through is worse. */
    DENY
}
