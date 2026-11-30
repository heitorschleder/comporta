# 0004 — HTTP contract: RateLimit-* headers, hashed client keys, no X-Forwarded-For

- Status: accepted
- Date: 2026-11-29

## Context and problem

The starter's filter decides what clients see and what ends up in Redis.

## Decision

- **Headers.** `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` (seconds until the full budget is back)
  on every matched response, from the IETF `RateLimit` header draft's earlier, widely implemented form. Refusals
  add `Retry-After` in seconds (rounded up, at least 1), which every HTTP client understands. The draft's later
  single structured `RateLimit` header is not used yet, because few clients parse it.
- **Body.** Refusals are `application/problem+json` (RFC 9457) with `title`, `status` and a `detail` that names the
  rule and the wait.
- **Client key.** The client is either a configured header (typically an API key) or the IP address. Header values
  are stored as a SHA-256 hash (`h:<hex>`), because Redis keys show up in `MONITOR`, `KEYS`, slow logs and
  backups, and an API key there is a leaked credential. IPs are stored as-is (`ip:<addr>`) so operators can read
  them. A request missing the header falls back to its IP, so anonymous traffic is still limited. The header is
  trusted as sent: the filter runs before authentication, so a client inventing a new value per request gets a
  new budget each time, the same flaw as trusting `X-Forwarded-For`. Use a header only when a gateway in front has
  already rejected unknown values (the README says so); validating keys inside the starter would mean knowing the
  application's credential store, which a limiter should not.
  The hash is unsalted, which is fine for high-entropy API keys but does not hide low-entropy values such as phone
  numbers from someone who can read Redis: they can enumerate the space. Applications that key on such values
  should pass an HMAC of them to the core library instead.
- **IP source.** `request.getRemoteAddr()` only. Parsing `X-Forwarded-For` in the filter would let any client pick
  its own budget by sending a different value each time. Behind a trusted proxy, Spring Boot's
  `server.forward-headers-strategy` sets the remote address correctly.
- **Rule matching.** Spring `PathPattern` against the path within the application (context path removed),
  optional method list (`GET` also covers `HEAD`, which Spring MVC serves with the GET handler), and the first
  matching rule wins. A request consumes from one rule only, so no tokens are
  taken by an earlier rule for a request a later rule refuses.

## Consequences

- Rule order matters: put specific paths before general ones.
- The filter runs at `HIGHEST_PRECEDENCE + 10`, before authentication, so refused requests cost no auth work. This
  is also why it cannot key on an authenticated user. For that, call `RedisRateLimiter` from code after
  authentication. The sample's verification-code endpoint shows the programmatic call, keyed on a body field.
