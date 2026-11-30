# Comporta

A rate limiter that every instance of a service shares through Redis. It works as a plain Java library and as a
Spring Boot starter that limits HTTP routes from configuration.

Two limits sit behind one `tryAcquire` call:

- **Token bucket** (`TokenBucket`): a client may burst up to `capacity`, then gets `refillTokens` per
  `refillPeriod`. Suits API traffic.
- **Sliding window** (`SlidingWindow`): at most `limit` in any `window`, counted exactly. Suits small, strict
  budgets such as verification codes or sign-in attempts.

Each decision is one Lua script that Redis runs atomically on its own clock. Instances cannot both take the last
permit, and clock drift between application hosts does not matter. Built for the
[vintem](https://github.com/heitorschleder/vintem) and [balaio](https://github.com/heitorschleder/balaio)
services, where a sign-in throttle or a checkout limit has to hold across replicas.

## Architecture

```
core/     comporta-core: Lettuce + two Lua scripts, no Spring
spring/   comporta-spring-boot-starter: comporta.* properties, servlet filter, Micrometer counter
sample/   a small API using both (filter rule + programmatic limit); compose runs two instances on one Redis
```

| Decision | ADR |
|---|---|
| GCRA for the token bucket, a sorted-set log for the sliding window, no fixed windows | [0001](docs/adr/0001-algorithms.md) |
| One Lua script per decision, Redis server time | [0002](docs/adr/0002-atomic-scripts-and-server-time.md) |
| Fail open by default, fail fast, 503 when failing closed | [0003](docs/adr/0003-redis-unavailable.md) |
| `RateLimit-*` headers, hashed client keys, no `X-Forwarded-For` parsing | [0004](docs/adr/0004-http-contract.md) |

The study guide (Portuguese) walks through both scripts with numbers: [docs/how-it-works.pt-BR.md](docs/how-it-works.pt-BR.md).

## Install

Neither artifact is published to a remote repository. Install them locally:

```bash
./gradlew publishToMavenLocal
```

```kotlin
repositories { mavenLocal() }
dependencies {
    implementation("io.github.heitorschleder:comporta-spring-boot-starter:0.1.0-SNAPSHOT") // Spring Boot 3.5
    // or, without Spring:
    implementation("io.github.heitorschleder:comporta-core:0.1.0-SNAPSHOT")
}
```

## Standalone (plain Java)

```java
// Every request waits for the limiter: one 200 ms bound on connect, handshake and commands, and no
// queueing while Redis is down.
RedisClient client = FailFastRedisClient.create(redisUrl, Duration.ofMillis(200));
// Connects on first use, so the service starts even while Redis is down.
RedisRateLimiter limiter = new RedisRateLimiter(client, "orders-api", FailurePolicy.ALLOW);

TokenBucket perApiKey = TokenBucket.of("create-order", 20, 10, Duration.ofSeconds(1));
Decision decision = limiter.tryAcquire(perApiKey, apiKey);
if (!decision.allowed()) {
    rejected = true; // answer 429 with Retry-After: decision.retryAfter()
}
```

This snippet is a test (`ReadmeExampleTest`). `RedisRateLimiter` is thread-safe; share one per application. A
second constructor takes a `StatefulRedisConnection` you already manage. `tryAcquire(limit, key, permits)` takes
several permits at once, or none.

`Decision` carries `allowed`, `limit`, `remaining`, `retryAfter` (zero when allowed), `resetAfter` (until the full
budget is back) and `degraded` (Redis was unreachable and the failure policy decided).

## Spring Boot

```yaml
comporta:
  redis:
    url: redis://localhost:6379   # Lettuce URI; rediss:// and credentials work
    timeout: 200ms                # connect and command timeout
  key-prefix: orders-api
  failure-policy: allow           # allow | deny
  rules:                          # checked in order, first match wins
    - name: search
      path: /api/search/**        # Spring PathPattern
      methods: [GET]              # empty = all methods; GET also covers HEAD
      client-key-header: X-Api-Key  # absent, or missing on a request → client IP
      token-bucket: { capacity: 10, refill-tokens: 10, refill-period: 1m }
    - name: sign-in
      path: /sessions
      methods: [POST]
      sliding-window: { limit: 5, window: 15m }
```

`HEAD` requests count against a rule that lists `GET`. Spring MVC answers `HEAD` with the `GET` handler, so the
server does the same work; without this, a client could call a GET-only route as `HEAD` without limit.

A rule with both algorithms or neither, a missing path, a bad number or a duplicate name stops startup with a
message that names `comporta.rules[i]`. Without rules the starter still provides the `RedisRateLimiter` bean for
programmatic limits, e.g. keyed by a field of the request body (see `VerificationCodeController` in the sample).
`comporta.enabled=false` turns everything off.

**`client-key-header` trusts the header.** The filter runs before authentication, so a client that sends a new
made-up value on every request gets a new budget every time. Key on a header only when something in front of the
service (a gateway) has already rejected unknown values; otherwise leave it out and limit by IP, or call
`RedisRateLimiter` from code once the caller is authenticated.

What clients see on a matched route:

| Situation | Status | Headers |
|---|---|---|
| Allowed | handler's | `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` (seconds until the budget is full) |
| Over the limit | `429` problem+json | the three above plus `Retry-After` (seconds) |
| Redis down, policy `allow` | handler's | none (there is no budget to report) |
| Redis down, policy `deny` | `503` problem+json | `Retry-After: 1` |

With Micrometer on the classpath and a `MeterRegistry` bean, `comporta.decisions` counts decisions by `rule` and
`outcome` (`allowed`, `denied`, `degraded`).

**Behind a proxy**, the client IP is `request.getRemoteAddr()`. Set `server.forward-headers-strategy=native` or
`framework` so Spring resolves it from the proxy's headers. The filter never reads `X-Forwarded-For` itself,
because any client can send one.

## Run the sample

```bash
docker compose up --build
```

This starts Redis and two instances of the sample API, `a` on `127.0.0.1:8520` and `b` on `127.0.0.1:8521`.
The search rule allows 10 requests per `X-Api-Key` value, then 10 per minute, and the two instances share that
budget. The sample does not check API keys, so a client could rotate the value; a real service would validate it
in front of the limiter (see above).

```bash
for i in $(seq 1 6); do
  curl -s -o /dev/null -w "a:%{http_code} " -H 'X-Api-Key: demo' '127.0.0.1:8520/api/search?q=rice'
  curl -s -o /dev/null -w "b:%{http_code}\n" -H 'X-Api-Key: demo' '127.0.0.1:8521/api/search?q=rice'
done
# five lines of "a:200 b:200", then "a:429 b:429"

# 3 verification codes per phone in any 10 minutes, across both instances (sandbox: the code is returned)
curl -s -H 'Content-Type: application/json' -d '{"phone":"+5511987654321"}' 127.0.0.1:8520/api/verification-codes
```

Stop Redis (`docker compose stop redis`) and both instances keep answering (policy `allow`). Each logs one warning
every 10 s. The catalog in the sample is sample data.

## Tests

```bash
./gradlew build
```

Requires Docker: Redis runs in Testcontainers. Among them:
- four instances (separate connections) × 32 threads on one key → exactly `capacity` / `limit` allowed;
- paused Redis (hung) and stopped Redis → the policy answers within the timeout;
- the application starts with no Redis, and connects once Redis appears;
- script cache flushed → the next call still works;
- API key and phone number never appear in Redis keys.

## Limits

- Standalone Redis (or a primary behind a single URI). Keys carry a hash tag, so a script touches one slot, but
  there is no `RedisClusterClient` constructor yet, so Redis Cluster is not supported. No local fallback limiter:
  while Redis is down, the failure policy decides alone.
- First matching rule wins; one request is checked against one rule.
- A sliding window keeps one entry per granted permit, so it is meant for small limits, not 10 000 per minute.
- Token bucket refill is rounded to whole microseconds per token.

---

Built with AI under the direction and review of Heitor Schleder.
