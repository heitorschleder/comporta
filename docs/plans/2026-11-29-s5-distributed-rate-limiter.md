# S5 — Comporta: distributed rate limiter Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Redis-backed rate limiter that several instances of a service share. It is usable from plain Java (standalone core) and from Spring Boot (starter with a servlet filter configured by properties).

**Architecture:** Three Gradle modules. `core/` uses Lettuce only, with no Spring: each algorithm is one Lua script that Redis runs atomically, using Redis server time (`TIME`), so instances never race and their clocks never matter. `spring/` is a Boot auto-configuration. It builds the core limiter from `comporta.*` properties and registers a filter that matches rules by path and method, keys clients by IP or by a hashed header, and writes `RateLimit-*` / `Retry-After` headers. A 429 comes back as a problem+json body. `sample/` is a Spring app; compose runs it twice against one Redis to show the shared limit.

**Tech Stack:** Java 21 toolchain, Spring Boot 3.5.16 BOM (`io.spring.dependency-management` 1.1.7), Gradle Kotlin DSL (wrapper copied from `spring-outbox-idempotency-starter`), Lettuce (version from the BOM), Redis 7 (`redis:7-alpine`), Micrometer (optional), JUnit 5 + Testcontainers `GenericContainer`.

**Spec:** `docs/superpowers/specs/2026-11-29-portfolio-roadmap-design.md` (satellite "rate limiter"); backlog item S5 ("Distributed rate limiter (Redis, Spring + standalone)"). Nothing to extract: vintem only has a Postgres sign-in throttle (ADR 0011 there), which is cited as the motivating case.

## Global Constraints

- Repo `heitorschleder/comporta`, **private**, from `repo-template`. "Comporta" = floodgate (Portuguese), in line with vintem/balaio/trama/urdume.
- Coordinates `io.github.heitorschleder:comporta-core` and `io.github.heitorschleder:comporta-spring-boot-starter`, `0.1.0-SNAPSHOT`; packages `io.github.heitorschleder.comporta` (core) and `io.github.heitorschleder.comporta.spring` (starter). `maven-publish` for `publishToMavenLocal` only.
- Properties prefix `comporta.*`.
- Public text in English; `docs/how-it-works.pt-BR.md` in Portuguese. README ends with "Built with AI under the direction and review of Heitor Schleder."
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. No brand names of reference companies.
- Compose ports bound to `127.0.0.1` (sample has no auth): sample A `8520`, sample B `8521`; Redis not published.

## Review Focus

1. Many instances (separate Redis connections) × many threads on one key → exactly `capacity` (token bucket) / `limit` (sliding window) allowed, never more (Task 2 `parallelInstancesNeverExceedCapacity`, Task 3 `parallelInstancesNeverExceedLimit`).
2. Redis hung or down → the request does not wait on Lettuce's default 60 s timeout. The policy (`ALLOW` default, `DENY` optional) applies within the configured timeout, and the decision is flagged `degraded` (Task 4 `pausedRedisAppliesPolicyWithinTimeout`, Task 4 `refusedConnectionAppliesPolicy`).
3. Raw API keys must never land in Redis key names (Task 5 `headerValueIsHashedInRedisKey`).
4. `X-Forwarded-For` must not be trusted by the limiter itself (spoofable). The IP comes from `getRemoteAddr()`, so a proxy setup uses Boot's `server.forward-headers-strategy` (Task 5 `forwardedForHeaderIsIgnored`).
5. Script cache flushed (Redis restart / `SCRIPT FLUSH`) → the next call still works (`NOSCRIPT` fallback to `EVAL`) (Task 2 `survivesScriptFlush`).

---

## File Structure

```
settings.gradle.kts, build.gradle.kts, gradle/wrapper/*, gradlew*    (copied pattern from S1)
.github/workflows/ci.yml                     ./gradlew build, temurin 21
core/build.gradle.kts                        java-library, lettuce-core api dep
core/src/main/java/io/github/heitorschleder/comporta/
  Limit.java                                 sealed interface Limit permits TokenBucket, SlidingWindow
  TokenBucket.java                           record + validation
  SlidingWindow.java                         record + validation
  Decision.java                              record (result)
  FailurePolicy.java                         enum ALLOW, DENY
  RedisRateLimiter.java                      public entry point, thread-safe
  LuaScript.java                             package-private: EVALSHA with NOSCRIPT fallback
core/src/main/resources/io/github/heitorschleder/comporta/token-bucket.lua
core/src/main/resources/io/github/heitorschleder/comporta/sliding-window.lua
core/src/test/java/.../RedisTestSupport.java  one shared redis:7-alpine container; FLUSHALL helper
core/src/test/java/.../TokenBucketTest.java, SlidingWindowTest.java, FailurePolicyTest.java, ReadmeExampleTest.java
spring/build.gradle.kts                      starter; compileOnly servlet/webmvc/micrometer
spring/src/main/java/io/github/heitorschleder/comporta/spring/
  ComportaProperties.java                    @ConfigurationProperties("comporta")
  ComportaAutoConfiguration.java             RedisClient, connection, RedisRateLimiter, filter
  RateLimitRule.java                         compiled rule: matcher + Limit + key source
  RateLimitFilter.java                       OncePerRequestFilter
spring/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
spring/src/test/java/.../RateLimitFilterTest.java, PropertiesValidationTest.java
sample/                                      Spring Boot app, Dockerfile, tests
compose.yaml, README.md, docs/adr/0001..0004, docs/how-it-works.pt-BR.md, docs/plans/<this plan>
```

---

### Task 1: Scaffold and core types

**Files:** root Gradle files, `core/build.gradle.kts`, `Limit`, `TokenBucket`, `SlidingWindow`, `Decision`, `FailurePolicy`, CI; test `core/src/test/.../LimitValidationTest.java`.

**Interfaces — Produces:**
- `sealed interface Limit permits TokenBucket, SlidingWindow { String name(); long capacity(); }` (capacity = max permits in one burst/window)
- `record TokenBucket(String name, long capacity, long refillTokens, Duration refillPeriod) implements Limit` and `static TokenBucket of(String name, long capacity, long refillTokens, Duration refillPeriod)`. Package-private `long emissionIntervalMicros()` = `max(1, refillPeriod.toNanos()/1000/refillTokens)`.
- `record SlidingWindow(String name, long limit, Duration window) implements Limit`, `capacity()` returns `limit`.
- `record Decision(boolean allowed, long limit, long remaining, Duration retryAfter, Duration resetAfter, boolean degraded)`. `retryAfter` is `Duration.ZERO` when allowed.
- `enum FailurePolicy { ALLOW, DENY }`

- [ ] Step 1: test `LimitValidationTest`: name must match `[A-Za-z0-9._-]{1,64}` (else `IllegalArgumentException`), capacity/limit/refillTokens ≥ 1, durations > 0 and window ≥ 1 ms; `TokenBucket.of("api", 10, 5, ofSeconds(1)).emissionIntervalMicros() == 200_000`.
- [ ] Step 2: run `./gradlew :core:test` → fails (no classes).
- [ ] Step 3: implement records with compact-constructor validation; CI workflow like S1.
- [ ] Step 4: `./gradlew :core:test` → pass. Commit `feat: core limit types`.

### Task 2: Token bucket (GCRA) in Lua + `RedisRateLimiter`

**Interfaces — Produces:**
- `public RedisRateLimiter(StatefulRedisConnection<String,String> connection, String keyPrefix, FailurePolicy failurePolicy)`
- `Decision tryAcquire(Limit limit, String clientKey)` = `tryAcquire(limit, clientKey, 1)`
- `Decision tryAcquire(Limit limit, String clientKey, int permits)` → `IllegalArgumentException` if `permits < 1` or `permits > limit.capacity()`.
- Redis key: `keyPrefix + ":{" + limit.name() + ":" + clientKey + "}"` (hash tag keeps cluster-safe single-slot).
- `LuaScript(String resourcePath)` with `List<Long> run(RedisCommands<String,String>, String key, String... args)`. It uses `evalsha`, and on `RedisNoScriptException` it runs `eval` with the source (which also caches it).

GCRA script (`token-bucket.lua`), all integers in microseconds, ARGV = interval T, capacity C, permits n:
```
now = TIME → sec*1e6+usec ; tat = max(GET key or now, now)
new_tat = tat + n*T ; allow_at = new_tat - C*T
if now < allow_at: return {0, floor((now + C*T - tat)/T), allow_at - now, tat - now}
SET key new_tat PX ceil((new_tat-now)/1000)
return {1, floor((now + C*T - new_tat)/T), 0, new_tat - now}
```
Return = {allowed, remaining, retryAfterMicros, resetAfterMicros}. Use `string.format('%d', …)` when SETting so Redis never stores `1.7e15`.

- [ ] Step 1: `TokenBucketTest` (shared container, `FLUSHALL` before each):
  - `burstUpToCapacityThenDenied`: `of("api",5,1,ofHours(1))`, 5× allowed with remaining 4,3,2,1,0; 6th denied, `retryAfter` within (59 min, 60 min], `degraded == false`.
  - `refillsOverTime`: `of("api",2,1,ofMillis(200))`, 2 allowed, 3rd denied; awaitility up to 1 s → allowed again.
  - `multiplePermits`: capacity 10, `tryAcquire(l,"k",7)` allowed remaining 3; `tryAcquire(l,"k",4)` denied; `permits 11` → IAE.
  - `keysAndLimitNamesAreIndependent`.
  - `keyExpiresWhenBucketWouldBeFull`: after one acquire on `of("api",10,10,ofSeconds(1))`, `PTTL` in (0, 1000].
  - `parallelInstancesNeverExceedCapacity`: 4 connections (4 limiters), 200 tasks on 32 threads, `of("api",50,1,ofHours(1))` → exactly 50 allowed.
  - `survivesScriptFlush`: acquire, `SCRIPT FLUSH`, acquire again → allowed.
- [ ] Step 2: run → fails. Step 3: implement. Step 4: pass. Commit `feat: token bucket (GCRA) in one Lua script`.

### Task 3: Sliding window log

`sliding-window.lua`, ARGV = window micros W, limit L, permits n, unique request id R:
```
now = TIME ; ZREMRANGEBYSCORE key -inf (now - W)   ; count = ZCARD
if count + n > L: oldest needed = ZRANGE key (count+n-L-1) same WITHSCORES
   return {0, max(L-count,0), score + W - now, (newest score) + W - now}
for i=1..n: ZADD key now R..':'..i
PEXPIRE key ceil(W/1000) ; return {1, L-count-n, 0, now + W - (oldest score)}
```
`R` is a random UUID created in Java per call (two calls in the same microsecond must not collide).

- [ ] Step 1: `SlidingWindowTest`: `allowsLimitPerWindow` (3/500ms: 3 allowed remaining 2,1,0; 4th denied, retryAfter in (0, 500ms]); `allowsAgainAfterWindow` (awaitility ≤ 1 s); `multiplePermitsUseOldestNeeded`; `deniedRequestsDoNotCount` (deny 10× then after window exactly 3 allowed again); `parallelInstancesNeverExceedLimit` (4 connections, 200 tasks, limit 50 / 1 h → 50); `keyExpiresAfterWindow` (`PTTL` ≤ window).
- [ ] Steps 2–4 as usual. Commit `feat: sliding window log limit`.

### Task 4: Failure policy

Catch `io.lettuce.core.RedisException` (covers timeout, connection, command errors) in `tryAcquire`. Return `Decision(policy == ALLOW, capacity, policy==ALLOW ? capacity : 0, policy==ALLOW ? ZERO : ofSeconds(1), ZERO, true)`. Log at WARN at most once every 10 s (an outage must not flood logs). Argument errors still throw.

- [ ] Step 1: `FailurePolicyTest`:
  - `pausedRedisAppliesPolicyWithinTimeout`: own container. Client with `ClientOptions.disconnectedBehavior(REJECT_COMMANDS)` and command timeout 200 ms. Pause the container (`DockerClientFactory…pauseContainerCmd`) → `ALLOW` limiter returns allowed + degraded in < 1 s, and a `DENY` limiter returns denied + degraded. Unpause → normal decisions resume.
  - `refusedConnectionAppliesPolicy`: connection is made, then the container is stopped → degraded decisions, no exception.
- [ ] Steps 2–4. Also add `ReadmeExampleTest` that runs the exact README standalone snippet. Commit `feat: fail-open/fail-closed when Redis is unreachable`.

### Task 5: Spring Boot starter

**Properties (`ComportaProperties`):**
```yaml
comporta:
  enabled: true
  redis: { url: redis://localhost:6379, timeout: 200ms }
  key-prefix: comporta
  failure-policy: allow          # allow | deny
  rules:
    - name: search
      path: /api/search/**       # PathPattern syntax
      methods: [GET]             # empty = all
      client-key-header: X-Api-Key   # absent → client IP
      token-bucket: { capacity: 10, refill-tokens: 5, refill-period: 1s }
      # or sliding-window: { limit: 3, window: 10m }
```
Startup fails with `IllegalStateException` that names the rule when it has both or neither algorithm, or when two rules share a name.

**Auto-config:** `@ConditionalOnClass(RedisClient)`, `@ConditionalOnProperty(comporta.enabled, matchIfMissing=true)`. Beans (each `@ConditionalOnMissingBean`): `RedisClient` named `comportaRedisClient` (destroyMethod `shutdown`) with `REJECT_COMMANDS` + `TimeoutOptions` of `redis.timeout`; `StatefulRedisConnection` (close); `RedisRateLimiter`. A `FilterRegistrationBean<RateLimitFilter>` is registered only in a servlet web app (`HIGHEST_PRECEDENCE + 10`), when rules are non-empty.

**Filter:** the first matching rule wins (order rules most specific first). The client key is `"ip:" + remoteAddr`, or `"h:" + sha256hex(header)` when the header is present (missing → IP). On every matched response: `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` (seconds, ceil). On deny:
- `429` with `Retry-After` (ceil seconds, min 1) and body `application/problem+json` `{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Rate limit 'search' exceeded. Retry in N s."}`;
- degraded deny → `503` with title "Service Unavailable" and detail "Rate limiter unavailable." plus `Retry-After: 1`.
If a `MeterRegistry` bean exists, it counts `comporta.decisions` tagged `rule` and `outcome` = `allowed|denied|degraded`.

- [ ] Step 1: `RateLimitFilterTest` (`@SpringBootTest` + MockMvc, tiny test controller, Redis container via `@DynamicPropertySource`):
  - `matchedRouteGetsHeaders`, `exceedingReturns429Problem` (status, `Retry-After`, problem JSON fields), `unmatchedRouteHasNoHeaders`, `methodFilterApplies`;
  - `separateApiKeysHaveSeparateBudgets`, `missingHeaderFallsBackToIp`, `headerValueIsHashedInRedisKey` (`KEYS *` contains no raw key), `forwardedForHeaderIsIgnored` (varying `X-Forwarded-For` still gets 429);
  - `redisDownFailOpen` (redis url to a closed port → 200, metrics outcome degraded), `redisDownFailClosedReturns503`;
  - `PropertiesValidationTest` with `ApplicationContextRunner`: both algorithms → context fails with message containing rule name; duplicate names; no rules → no filter bean but `RedisRateLimiter` bean present.
- [ ] Steps 2–4. Commit `feat: Spring Boot starter with rule-based servlet filter`.

### Task 6: Sample app, compose, docs

- `sample/`: `GET /api/search?q=` over an in-memory list of ~20 sample products (labeled sample data). It is limited by the `search` rule shown above, keyed by `X-Api-Key`. `POST /api/verification-codes {"phone": "+55..."}` uses `RedisRateLimiter` programmatically with `SlidingWindow.of("verification-codes", 3, 10 min)` keyed by phone. It returns `201 {"code":"123456","sandbox":true,"note":"Sandbox: the code is returned instead of sent."}`; over the limit → 429 problem with `Retry-After`. The response also names the instance (`INSTANCE_NAME` env) so the shared limit is visible.
- `sample/src/test/.../SampleFlowTest`: 10 searches OK and the 11th is 429; 3 codes OK and the 4th is 429; two app contexts on one Redis share the budget (5 calls on A plus 6 on B → the 11th is 429).
- `compose.yaml`: `redis:7-alpine` (healthcheck `redis-cli ping`), `sample-a`, `sample-b` (same image, `INSTANCE_NAME`), ports `127.0.0.1:8520/8521`.
- README covers: why (vintem's per-CPF throttle lives in Postgres; this is the shared-Redis version), install (`publishToMavenLocal`), standalone snippet, Spring properties, headers, failure policy, proxy note (`server.forward-headers-strategy`), Redis Cluster note (hash tag), compose demo with curl loop across both ports, and limits (no local fallback limiter, first matching rule wins, tokens of allowed requests are not refunded).
- ADRs: 0001 GCRA + sliding log (and why not fixed window); 0002 Lua + Redis server time; 0003 fail-open default, REJECT_COMMANDS + short timeout, 503 on fail-closed; 0004 `RateLimit-*` header names, hashed header keys, no `X-Forwarded-For` parsing.
- `docs/how-it-works.pt-BR.md`: study guide walking through both scripts with a worked example.
- [ ] Verify: `./gradlew build` green; `docker compose up -d --build`, curl both ports until a 429, `docker compose down -v`. Commit `feat: sample, compose, README, ADRs and study guide`.
