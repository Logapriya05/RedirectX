# Architecture decisions

Format: context → decision → alternatives → consequences.

## ADR-001 Spring Boot 3.5 and Java 21 (replacing the generated Boot 4.1 / Java 17 skeleton)
- **Context:** The repo was a Spring Initializr skeleton on Boot 4.1.0 / Java 17. The build spec mandates Java 21 and Spring Boot 3.x.
- **Decision:** Boot 3.5.16 (latest 3.x patch at the time), Java 21. Package renamed `com.logapriya.RedirectX` → `com.logapriya.redirectx` (Java packages are lowercase by convention). Lombok removed; records and plain classes keep the code explicit.
- **Alternatives:** Stay on Boot 4.1 (newer, but contradicts the spec and much less interview material and docs exist for it).
- **Consequences:** Upgrading to Boot 4 later is a separate, deliberate task.

## ADR-002 Short codes: SecureRandom Base62, 7 chars, DB unique constraint + bounded retry
- **Context:** Codes must be unique and should not be enumerable.
- **Decision:** Uniform random value in [0, 62^7) from `SecureRandom`, Base62-encoded and zero-padded. `UNIQUE (short_code)` is the only uniqueness guarantee. Each insert attempt runs in its own transaction; on a `uq_links_short_code` violation a new candidate is tried, up to 5 attempts, then 503. Custom aliases go through the same constraint and fail fast with 409.
- **Math:** N = 62^7 ≈ 3.52×10^12. With n existing codes, P(one candidate collides) = n/N. At 10 M links that is 2.8×10^-6 per attempt; the probability that all 5 attempts collide is (n/N)^5 ≈ 2×10^-28. By the birthday bound, the first collision is expected after about √(πN/2) ≈ 2.35 M codes, which is why the retry path must exist and is tested.
- **Alternatives:** DB sequence + Base62 (no collisions, but sequential codes are guessable and leak volume); hash of URL (same URL → same code across users, and collisions still possible); check-then-insert (races under concurrency).
- **Consequences:** Deterministic tests use a scripted generator bean to force collisions.

## ADR-003 Redirect semantics: 302 + `Cache-Control: no-store`; 404 / 410 / 400
- **Decision:** Active → 302. Disabled or expired → 410 Gone. Unknown or deleted → 404. Malformed code → 400 (rejected before touching Redis or the DB).
- **Alternatives:** 301 is cached permanently by browsers/proxies, so edits, disables and analytics would silently stop working for returning visitors.
- **Consequences:** Every visit reaches the server (needed for analytics and for disable to take effect).

## ADR-004 Redis cache-aside with versioned compare-and-set writes
- **Context:** Plain "delete key on update" has a race: a reader loads ACTIVE from the DB, the owner disables, the cache is deleted, then the slow reader writes its stale ACTIVE copy back, and the disabled link redirects until the TTL expires.
- **Decision:** Key `link:v1:{code}`, a hash `{ver, data}`. All writes go through a Lua script that refuses to overwrite a higher `ver` with a lower one. `ver` is the JPA `@Version` of the row. After an edit, disable or delete commits (`@TransactionalEventListener(AFTER_COMMIT)`), the new state (a tombstone for disabled/deleted) is written instead of deleting the key. TTL = min(1 h, time until `expires_at`). Expiry is re-checked on every hit. Redis calls have a 200 ms timeout; on error the request falls back to PostgreSQL and does not try to repopulate. A failed post-commit write is queued in memory and retried every 2 s.
- **Alternatives:** Delete-on-write (the race above); write-through inside the transaction (cache could get a value that is later rolled back); no cache.
- **Consequences:** Residual risk: if the app crashes while Redis is unreachable during an update, a stale entry can live until its TTL (≤ 1 h). Documented in known limitations.

## ADR-005 Click capture: non-blocking in-memory queue → batched outbox insert
- **Context:** The spec requires the redirect response not to depend on analytics. A synchronous outbox INSERT per redirect adds a DB write to the hot path and would fail redirects that were served from Redis while PostgreSQL is down.
- **Decision:** The request thread builds a `ClickEvent` and calls `offer()` on a bounded `ArrayBlockingQueue` (10 000). A single writer thread batch-inserts up to 500 events into `outbox_events`. If the queue is full, the event is dropped and counted (`redirectx_clicks_dropped_total`) instead of slowing the redirect.
- **Alternatives:** Synchronous outbox insert in the redirect (no loss window, +1 DB write per redirect; worth benchmarking in Phase 2); publish straight to Kafka from the request (dual-write problem, and Kafka latency in the hot path).
- **Consequences:** At-most-once from the request into the outbox: events still in memory are lost if the JVM crashes (graceful shutdown drains them). From the outbox onward, delivery is at-least-once.

## ADR-006 Transactional outbox + poller, at-least-once delivery, idempotent consumer
- **Decision:** `OutboxPublisher` polls every second with `SELECT … FOR UPDATE SKIP LOCKED`, sends each row and marks it `published_at` only after the transport confirms (Kafka `acks=all`, idempotent producer, `send().get()`). On failure: `attempts+1`, exponential backoff (2 s … 5 min), and the batch stops so a dead broker does not cost one timeout per row. Rows reaching 10 attempts stay as "dead" rows (gauge `redirectx_outbox_dead`). The consumer side (`ClickAggregator`) inserts the raw click with `ON CONFLICT (event_id) DO NOTHING` and applies aggregate upserts only when that insert succeeded, all in one transaction.
- **Alternatives:** CDC/Debezium (more infrastructure than the MVP needs); Kafka transactions / "exactly-once" (does not cover the DB side effects).
- **Consequences:** Duplicates are expected and harmless. Ordering is per partition (key = link id) but aggregates are commutative counters, so order does not matter.

## ADR-007 Kafka optional, with a local transport adapter
- **Context:** Must run on an 8 GB laptop; Kafka costs ~600 MB.
- **Decision:** `ClickEventTransport` interface. `local` (default) hands the outbox payload straight to the same `ClickAggregator`; `kafka` publishes to `redirectx.click-events.v1` and a `@KafkaListener` consumes. Retry: 3 exponential retries, then `DeadLetterPublishingRecoverer` → `redirectx.click-events.v1.DLT`. `InvalidEventException` (bad JSON / unknown schema) and FK violations skip retries.
- **Consequences:** The outbox and idempotency logic is identical in both modes; only the hop changes.

## ADR-008 Auth: stateless JWT (HS256) via Spring Security resource server
- **Decision:** BCrypt password hashes; HS256 tokens issued with Nimbus (already a Spring Security dependency, so no extra JWT library). Subject = user id; every link query filters by the id from the token. Another user's link returns 404 rather than 403, so ids cannot be probed. CSRF off because the credential is a header, not a cookie. Login compares against a dummy hash for unknown emails, to reduce timing-based user enumeration.
- **Consequences:** No refresh tokens or revocation in the MVP; token TTL is 2 h. The token is kept in `localStorage` (XSS exposure; an httpOnly cookie + CSRF is the Phase 2 option).

## ADR-009 Soft delete; expiry derived at read time
- **Decision:** `DELETE` sets `status = DELETED`; the row and code stay, so a code is never reissued (a reissued code would send old shared links to a new owner's destination). `EXPIRED` is not stored; it is computed from `expires_at`.
- **Consequences:** No expiry cleanup job is needed for correctness; one for raw click retention is Phase 2.

## ADR-010 Privacy: no raw IPs or user agents stored
- **Decision:** Visitor key = first 128 bits of HMAC-SHA256(secret, `UTC date | IP | User-Agent`). The date rotates the key daily, so visitors cannot be tracked across days. Only the referrer *domain* and a coarse device class are stored. No geolocation.
- **Consequences:** "Unique visitors" is a per-day estimate; the range total is a sum of daily uniques (labelled as such in the UI).

## ADR-011 Batched, set-based aggregation and a pending-only outbox index
- **Context:** The k6 run showed analytics draining ~1,000 events/s against ~4,800 redirects/s. Investigation found two causes: one transaction of ~5 statements per event, and an outbox poll query that scanned the primary key past every already-published row (159 ms per batch at 527k rows).
- **Decision:** `ClickAggregator.applyBatch`: one `INSERT … SELECT FROM unnest(arrays) ON CONFLICT (event_id) DO NOTHING RETURNING event_id` decides which events are new; the batch is combined in memory and written as one upsert per (link, day), (link, hour), (link, day, referrer), with keys sorted so concurrent consumers lock rows in the same order. Runs under a JDBC savepoint on the caller's connection (first written as `REQUIRES_NEW`, which deadlocked against the publisher's row locks; see DAILY_LOG 2026-12-21 and the `ClickAggregator` Javadoc). If a batch fails (e.g. an unknown link id), events are retried one by one so a single bad event cannot block the rest. Kafka consumer becomes a batch listener with concurrency 3 (= partitions), reporting a bad record by index with `BatchListenerFailedException`. Migration V3 adds a partial index on `outbox_events(id) WHERE published_at IS NULL`; published rows older than 24 h are purged every 10 minutes.
- **Alternatives:** Parallel per-event workers (more connections and row-lock contention on hot links); dropping the raw `click_events` dedup table (loses idempotency).
- **Consequences:** Measured drain rate ~12,200 events/s (docs/performance.md). DLT headers now name `BatchListenerFailedException` as the cause; the original message is in `kafka_dlt-exception-message`.

## ADR-012 Abuse protection: Redis fixed-window limits, locked quota, report queue with admin moderation
- **Rate limits:** one Lua call does `INCR` + `PEXPIRE` on `rl:{bucket}:{key}:{window}`. Buckets: link creation per user (30/min), login+register per IP (20/min), redirects per IP (600/min), abuse reports per IP (10/h). 429 + `Retry-After`. **Fails open** on Redis errors (counted), so a Redis outage never blocks redirects. Alternatives: token bucket / sliding window (smoother, more complex), Bucket4j (new dependency), in-memory limits (wrong with more than one instance).
- **Quota:** max non-deleted links per user (1000). Checked inside the create transaction after `SELECT … FOR UPDATE` on the owner's `users` row, so concurrent creates by one user serialise and cannot overshoot (tested with 10 threads, quota 2 → exactly 2). Other users are not blocked.
- **Abuse reports:** public `POST /api/v1/abuse-reports` (anonymous allowed, rate limited). `users.role` (USER/ADMIN) is put in the JWT `roles` claim and mapped to `ROLE_*`; `/api/v1/admin/**` requires ADMIN. Disabling from a report resolves all open reports on that link and goes through the normal cache-invalidation path. No API grants admin; promotion is a deliberate SQL step.
- **Audit:** `audit_events` rows written in the same transaction as the change (create, update, disable, delete, admin disable, dismiss).
- **Retention:** daily job deletes `click_events` and `link_daily_visitors` older than 90 days in 5,000-row chunks; aggregates are kept.

## ADR-013 Hand-rolled circuit breaker for Redis, shared by the cache and the rate limiter

**Context.** With Redis down, every Redis call on the redirect path waited out the 200 ms client timeout. A redirect makes two such calls: the per-IP rate limit check and the cache lookup.

**Decision.** A small `CircuitBreaker` class (CLOSED, OPEN, HALF_OPEN), as **one shared bean**, guards every Redis call from `LinkCache` and `RateLimiter`. After 5 consecutive failures it opens for 5 s: cache calls go straight to PostgreSQL and the rate limiter fails open without calling Redis. Then one call probes Redis: success closes the circuit, failure opens it for another 5 s. Cache writes skipped while it is open go to the existing retry queue, so invalidations are not lost.

**Correction (2026-12-22).** The first version (PR 6) guarded only the cache. Its measurement used `RATE_LIMIT_REDIRECT=0`, so it missed that the rate limiter still called Redis on every redirect. With the default limit (600/min) and Redis shut down, main measured 5 redirects at ~0.42 s and then ~0.21 s for every request after that. Sharing the breaker fixed it.

**Why not Resilience4j.** About 70 lines cover the one place we need it, there is no new dependency, and the state machine is easy to explain and unit test. If more call sites need breakers, retries or bulkheads, switch to Resilience4j.

**Consequence.** Measured locally with the default rate limits and Redis shut down: 2 redirects at ~0.42 s, 1 at ~0.21 s, then about 7–11 ms each (12 requests). `RedirectCacheIT` checks this through the full app with a paused Redis container. While the circuit is open, PostgreSQL takes all redirect reads and rate limits are not enforced.

## ADR-014 Free-tier deployment: one Docker image on Render, Neon PostgreSQL

**Context.** The portfolio demo needs a public URL at no cost (Logapriya chose "free tiers only"). The app must fit in 512 MB / 0.1 CPU.

**Decision.**
- One Docker image serves both the API and the built React dashboard (same origin, so no CORS and only one free service), deployed on a Render free web service via `render.yaml`.
- Redis runs on Render's free Key Value instance over the private network.
- PostgreSQL is on Neon's free plan, because Render's free Postgres is deleted after 30 days.
- No Kafka (local transport).
- A `prod` Spring profile adjusts the pool size, port, forwarded headers, actuator exposure and health groups.
- JVM flags: `MaxRAMPercentage=60`, SerialGC, C1 only (`TieredStopAtLevel=1`) for a small footprint and faster startup on a slow CPU.

**Alternatives.** A small VPS (always on, costs money), or a separate static host for the frontend (two URLs plus CORS for no gain here).

**Consequence.** It costs $0, but there's a ~2.5 min cold start after 15 minutes idle (measured locally at the same limits). Redis data is lost on restart, which is acceptable for a cache.

## ADR-015 Tracing with Micrometer + OpenTelemetry, local Prometheus/Grafana/Jaeger

**Context.** Phase 2 asks for OpenTelemetry traces and Prometheus/Grafana dashboards. Metrics already existed. The open question was where a slow redirect spends its time: rate limiting, the Redis lookup, or PostgreSQL.

**Decision.**
- Use Spring Boot's Micrometer Observation API with the OpenTelemetry bridge, exporting over OTLP. Spans come from HTTP (Boot), Redis (Lettuce `MicrometerTracing`, which Boot 3.5 does not wire by default), JDBC (`datasource-micrometer` 1.5.1, built for Boot 3.5) and Kafka (Spring Kafka observation).
- Tracing is **off by default** (`TRACING_ENABLED`). The free deployment has no collector, and the JDBC proxy and Redis span hook add per-call work.
- Noise is filtered: security filter spans, `@Scheduled` spans, `/actuator/**`, and JDBC queries outside a span.
- Locally, a Compose profile runs Prometheus, Jaeger (all-in-one, in memory) and Grafana, with a provisioned dashboard generated from `observability/generate-dashboard.py`.
- Redirect latency uses a histogram (`percentiles-histogram`), so p95/p99 can be aggregated in PromQL instead of precomputed per instance.

**Alternatives.**
- OpenTelemetry Java agent: no code, but it instruments much more and is harder to explain.
- Grafana Tempo instead of Jaeger: heavier to run on an 8 GB laptop.
- Hosted Grafana Cloud: needs an account and would send data off the machine.

**Consequences.** A redirect trace shows each Redis command and SQL query with its duration (see docs/observability.md). The redirect and the asynchronous analytics are separate traces, because the outbox doesn't carry trace context yet.

## ADR-016 Cache-miss coalescing, DB socket timeout, operator tools for the outbox
- **Context:** The completion checklist asked for stampede control, a DB-outage test, Kafka lag/DLQ metrics and a way to recover stuck outbox rows. Writing `DatabaseOutageIT` showed a real defect: with PostgreSQL paused (a partition, not a clean shutdown) a query on an existing pooled connection had no socket timeout and could wait forever, so redirect threads would hang instead of returning 503.
- **Decision:**
  - **Single-flight per short code, in-process** (`RedirectService.loadOnce`, a `ConcurrentHashMap<String, CompletableFuture>`). The first miss queries PostgreSQL; concurrent misses on the same code wait for that result. A failed load fails all its waiters and is not remembered, so the next request retries.
  - **pgjdbc `socketTimeout`** = `DB_SOCKET_TIMEOUT_SECONDS` (default 30 s; 3 s in tests) and Hikari `validation-timeout` 2 s. With the 3 s connection timeout a miss during a DB partition now fails in ~4 s.
  - **Outbox operator endpoints** under `/api/v1/admin/outbox` (status, requeue dead rows), audited, instead of asking operators to run SQL. Retry delays get ±20% jitter.
  - **Kafka metrics:** `redirectx.kafka.retries` (retry listener) and `redirectx.kafka.dead_lettered{exception}` (wrapping the DLT recoverer); consumer lag comes from the Kafka client metrics Spring Boot already binds.
  - **OpenAPI** via springdoc (spec at `/v3/api-docs`, Swagger UI at `/swagger-ui.html`; both off in `prod`). A copy is committed as `docs/openapi.json`.
  - **`X-Request-Id`** on every response and in every log line (`RequestIdFilter`, MDC).
- **Alternatives:** A Redis lock for cross-instance coalescing adds a round trip to every miss and a failure mode while Redis is the thing that's sick; with one to a few instances, in-process coalescing caps the load at one query per code per instance. Negative caching of unknown codes was left out: the per-IP rate limit already bounds it, and it would need its own invalidation on create. A DLQ replay endpoint was not built: replay is rare and deliberate, and the Kafka console tools in `docs/runbook.md` show exactly what is sent.
- **Consequences:** One new dependency (springdoc). Queries longer than the socket timeout now fail; none of the app's queries come close (the retention purge deletes in batches). Waiters of a slow load are held for up to that load's timeout.
