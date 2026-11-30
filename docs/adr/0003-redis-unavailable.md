# 0003 — When Redis is unavailable: fail open by default, fail fast, 503 when failing closed

- Status: accepted
- Date: 2026-11-29

## Context and problem

Every limited request waits for Redis. Lettuce's defaults are a 60 s command timeout, and commands queue while a
connection is down. Under those defaults a Redis outage turns into an outage of every service that uses the
limiter. The question is what a request gets when Redis cannot answer.

## Considered options

1. Throw: every caller has to handle it, and most would turn it into a 500.
2. **A failure policy**: `ALLOW` (fail open) or `DENY` (fail closed), with the decision flagged `degraded`.
3. A local in-memory limiter as fallback: some protection during an outage, but per-instance budgets (N instances
   allow N times the limit) and a second implementation to keep consistent.

## Decision

- Option 2. `ALLOW` is the default, because a limiter outage should not take the service down. `DENY` is for limits
  that guard against abuse, such as sign-in attempts, where letting traffic through is worse.
- Fail fast: the starter sets `DisconnectedBehavior.REJECT_COMMANDS` and uses `comporta.redis.timeout` (200 ms)
  for both connect and command timeouts. The README shows the same settings for standalone use.
- Connect lazily: the `RedisClient` constructor opens the connection on first use, so an application starts while
  Redis is down. A failed attempt is retried at most once a second, and a request never waits on another
  thread's attempt.
- Over HTTP, a degraded denial is `503 Service Unavailable` with `Retry-After: 1`, not `429`: the client did not
  exceed anything. Degraded responses carry no `RateLimit-*` headers, since there is no budget to report.
- An outage logs one warning every 10 s, not one per request.

## Consequences

- During an outage under `ALLOW`, limits are not enforced at all. `comporta.decisions{outcome="degraded"}` makes
  that visible.
- Option 3 stays open as a later addition if a service needs some protection during outages.
