# 0001 — GCRA token bucket and a sliding window log, no fixed windows

- Status: accepted
- Date: 2026-11-29

## Context and problem

Two kinds of limits come up in the portfolio's services:
- **API traffic per client** (search, checkout). A client may burst, then must settle to a steady rate.
- **Small strict budgets** (sign-in attempts, verification codes). "At most 5 in 15 minutes" must mean exactly
  that, at any moment.

## Considered options

1. **Fixed window counter** (`INCR` + `EXPIRE` per minute). One key, cheap. But a client can spend the whole
   budget at 12:00:59 and again at 12:01:00, so twice the limit gets through in two seconds.
2. **Sliding window counter** (two fixed windows, weighted). Cheap, but approximate: the weighting assumes requests
   were spread evenly over the previous window.
3. **Token bucket stored as (tokens, last refill)**. Natural to explain, but two fields, and the token count is
   fractional.
4. **GCRA** (generic cell rate algorithm). The same behaviour as a token bucket, stored as one integer: the time at
   which the bucket would be full again ("theoretical arrival time").
5. **Sliding window log** (a sorted set of timestamps per client). Exact. Memory grows with the limit.

## Decision

- `TokenBucket` is implemented with **GCRA** (4). One integer per client, all arithmetic in integer microseconds,
  and the key expires exactly when the bucket would be full again, which is the same as having no key.
- `SlidingWindow` is a **log** (5). It is only offered for small limits, where its memory cost is a handful of
  entries per client, and it is the only option whose answer is exact.
- No fixed windows. Their boundary burst is the bug a limiter exists to prevent.

## Consequences

- The token bucket refill is rounded to whole microseconds per token (`emissionIntervalMicros`). At one token per
  hour or one per microsecond the rounding error is under a microsecond per token.
- A sliding window with a limit of 10 000 would keep 10 000 entries per client. The README says it is meant for
  small limits.
- Denied requests are not recorded in the log, so a client that keeps retrying does not push its own wait further
  out.
