package io.github.heitorschleder.comporta;

import java.time.Duration;
import java.util.Objects;

/**
 * Up to {@code capacity} permits at once, refilled at {@code refillTokens} per {@code refillPeriod}.
 * Suits API traffic: a client may burst, then settles to the refill rate.
 */
public record TokenBucket(String name, long capacity, long refillTokens, Duration refillPeriod) implements Limit {

    public TokenBucket {
        Limit.checkName(name);
        Limit.checkPositive("capacity", capacity);
        Limit.checkPositive("refillTokens", refillTokens);
        Objects.requireNonNull(refillPeriod, "refillPeriod");
        if (refillPeriod.toNanos() / 1000 < 1) {
            throw new IllegalArgumentException("refillPeriod must be at least 1 microsecond, got: " + refillPeriod);
        }
    }

    public static TokenBucket of(String name, long capacity, long refillTokens, Duration refillPeriod) {
        return new TokenBucket(name, capacity, refillTokens, refillPeriod);
    }

    /** Microseconds between two refilled tokens, at least 1 (the rounding error is under a microsecond per token). */
    long emissionIntervalMicros() {
        return Math.max(1, refillPeriod.toNanos() / 1000 / refillTokens);
    }
}
