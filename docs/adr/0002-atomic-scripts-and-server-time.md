# 0002 — One Lua script per decision, on Redis server time

- Status: accepted
- Date: 2026-11-29

## Context and problem

Several instances of a service decide for the same client at the same moment. A read-then-write from the
application (`GET`, compute, `SET`) lets two instances both read "1 left" and both allow. Each instance also has
its own clock, and they drift.

## Considered options

1. `WATCH`/`MULTI` optimistic transactions: correct, but they retry under contention, which is exactly when a
   limiter is busiest.
2. Distributed lock around the read-modify-write: an extra round trip, and a lock to expire and debug.
3. **A Lua script per decision**: Redis runs scripts one at a time, so read, compute and write are atomic, in a
   single round trip.

For time:
1. Pass the application's `System.currentTimeMillis()` as an argument: every instance's clock error leaks into
   every decision.
2. **Call `TIME` inside the script**: one clock for everyone, the Redis server's.

## Decision

A script per algorithm (`token-bucket.lua`, `sliding-window.lua`) that reads `TIME` itself. Scripts run with
`EVALSHA`. The SHA is computed locally, and on `NOSCRIPT` (Redis restarted, `SCRIPT FLUSH`) the call falls back to
`EVAL`, which caches the script again. Since Redis 5, scripts replicate their effects rather than the script, so
calling `TIME` before a write is allowed.

Keys are `prefix:{tb|sw:limit:client}`. The algorithm is part of the key, so switching a limit between token
bucket and sliding window under the same name never meets a key of the other type (`WRONGTYPE`). The braces are a
hash tag, so every key a decision touches is in one slot. That is a precondition for Redis Cluster, but the limiter
only takes a standalone `RedisClient` or connection today; Cluster support would need a `RedisClusterClient`
constructor.

## Consequences

- Correct under any number of instances: tested with four connections × 32 threads on one key, where exactly
  `capacity` requests are allowed.
- Lua numbers are doubles, which is exact for integers up to 2^53. Microsecond timestamps (~1.8 × 10^15) fit.
  Redis 7 converts numbers passed to `redis.call` with 17 significant digits, which is exact; the scripts still
  pass timestamps through `string.format('%d', …)` so the stored value is a plain integer string (Lua's own
  `tostring` would give 14 digits and `1.8e+15`).
- After a limit's settings change (rolling deploy, or relaxing a limit during an incident), the GCRA state is
  clamped to at most one full bucket under the new settings, and `remaining` is never negative.
- The limiter now depends on Redis's clock. A Redis failover to a replica with a different clock could shift budgets
  by the clock difference, once.
