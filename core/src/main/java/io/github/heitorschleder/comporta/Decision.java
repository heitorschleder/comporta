package io.github.heitorschleder.comporta;

import java.time.Duration;

/**
 * The outcome of one {@code tryAcquire}.
 *
 * @param allowed     whether the permits were granted
 * @param limit       the limit's capacity
 * @param remaining   permits still available right after this decision
 * @param retryAfter  how long until the same request would be allowed; zero when allowed
 * @param resetAfter  how long until the client's full budget is back
 * @param degraded    Redis could not be reached and the {@link FailurePolicy} decided instead of the limit
 */
public record Decision(
        boolean allowed, long limit, long remaining, Duration retryAfter, Duration resetAfter, boolean degraded) {}
