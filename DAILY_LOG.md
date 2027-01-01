# Daily log

## 2027-01-01 — Rebrand: Ink, Leaf and White

The owner's logo, redrawn as SVG, with a matching favicon, app icon and README header. Colours are sampled from it:
Ink #111519 and Leaf #9CCE45. The dashboard now has a sidebar with Home, My links and Analytics, a white theme
(default) and an optional dark theme, with the choice saved in the browser. No API or backend change. Leaf on white
fails contrast as text, so the white theme uses deeper greens for text and chart bars.

Verified: `npm run build` and `npm run lint` (no errors); text contrast at least 4.5:1 and borders/bars at least 3:1 in
both themes; the built dashboard served by the Spring Boot jar in Chromium with the CSP on and no console errors; no
sideways overflow on the links and moderation pages from 360 to 1920 px. Backend tests were not rerun locally
(no Java change); CI runs them.



## 2026-12-23 — External review: security headers, prod secret check, Dependabot

Checked the external review (docs/review-response.md) against the code. Added a Content-Security-Policy and
Referrer-Policy, a `prod`-only check that refuses to start without the two secrets, Dependabot, and a backup/restore
section in docs/deployment.md. Verified: `ApiContractIT` 3/3, `ProductionSecretsCheckTest` 2/2, the dashboard and
Swagger UI load in Chromium with the policy and no console errors, and a `prod` start without secrets exits with a
clear message. Not run: the Neon restore drill (needs the owner's login).

## 2026-12-23 — Dead-letter replay run end to end; two Kafka fixes

**Run here** (Kafka 3.9.1 broker from the official archive, app with `ANALYTICS_TRANSPORT=kafka`): stopped PostgreSQL, sent one valid click and one malformed record. Both reached the DLT (DLT offsets +2). After restarting PostgreSQL the link had 0 clicks. The runbook's replay command (narrowed to the event id) brought it to 1; replaying the same event again left it at 1, with 1 raw row.

**Found and fixed:**
- `redirectx_kafka_retries_total` stayed 0 during that outage: batch-level retries are reported through the batch overload of Spring Kafka's `RetryListener`, which the counter did not implement.
- When a malformed record followed a good one and the DB was down, the whole batch failed with the DB error, so the malformed record was dead-lettered with the wrong reason. The consumer now reports a failure in the "good prefix" at that record's own index.
- Runbook: the inspect output has binary headers, so filter it with `grep -a`.
- The dead-letter counter was tagged with Spring's wrapper exception; it now tags the real cause.

**Grafana viewed for the first time** (image pulled today): all 18 panels render with data under traffic and a Redis outage. The Kafka lag panel showed an extra unlabelled series; query fixed. Screenshot: docs/images/grafana-dashboard.png.

**Tests:** new `KafkaPipelineIT.dbOutageDeadLettersOnlyTheFailingEventAndReplayCountsItOnce` (pauses PostgreSQL, checks retries happen first, the event lands in the DLT, and a double replay counts once). `KafkaPipelineIT` 6/6.

## 2026-12-22 — Completion checklist: audit and gap fixes

Checked RedirectX against the implementation checklist (211 items). Item-by-item evidence: docs/completion-matrix.md.

**Gaps closed:**
- OpenAPI spec + Swagger UI (springdoc; off in `prod`); copy in docs/openapi.json.
- `X-Request-Id` on every response and in every log line, with the trace id.
- Concurrent cache misses on one code share one DB query (ADR-016).
- PostgreSQL outage test. **It found a real defect:** with the DB partitioned, a query on a pooled connection could wait forever. Added a JDBC socket timeout; an uncached redirect now fails with 503 in ~4 s, cached ones keep working, recovery needs no restart.
- Out-of-order / late event test; capture-queue backpressure test; referrer length guard; retry jitter.
- Kafka retry and DLT counters; consumer lag gauge; 5 new dashboard panels (outbox dead rows, Kafka lag, retries/DLT, DB query time, pool), 18 in total.
- Admin outbox status and "requeue dead rows" endpoint (audited).
- Compose health checks for Redis and Kafka.
- UI: public "Report an abusive link" form; analytics shows when it was updated and how many clicks are still processing.
- docs/runbook.md (Redis outage, Kafka outage, outbox backlog, DLQ replay, DB outage); failure matrix with detection, impact, recovery and test; redirect sequence, event flow and ER diagrams.

**Verification:** fresh clone of the branch: `./mvnw -B verify` 84 tests, 0 failures (41 unit, 43 integration), plus `npm ci && npm run build`. The first clean run had 1 failure from test order (a click captured during the DB-outage test landed in the next test's tables); fixed in the tests and re-run green. Smoke test 13/13 against the jar. Every dashboard metric name checked against `/actuator/prometheus`.

**Not run here:** the DLQ replay console commands (documented, not executed end to end). Grafana still not rendered (image not pullable).

## 2026-12-22 — Phase 2: OpenTelemetry traces + Prometheus/Grafana dashboard

**Built:**
- Micrometer → OpenTelemetry → OTLP tracing for HTTP, Redis, JDBC and Kafka, off by default (ADR-015).
- Compose profile `observability` (Prometheus, Jaeger, Grafana).
- A 13-panel RedirectX dashboard, provisioned automatically.
- Redirect latency histogram.
- docs/observability.md.

**Run here:**
- Prometheus 3.4.1 and Jaeger 2.6.0 (official release binaries; Docker Hub was rate-limited) against the app with `TRACING_ENABLED=true`.
- Traffic: 20 links, 60 s of load, 40 s with Redis shut down, then 40 s more.
- **Every dashboard query returned data from Prometheus** over that window:
  - redirect rate up to ~2,370/s, mostly 429s from the per-IP limit;
  - in-app p95 3–6 ms normally and ~0.22 s at the moment Redis went down;
  - cache `skipped` up to ~54/s while the circuit was open;
  - circuit gauge 0 → 1 → 0;
  - outbox backlog peak 23, back to 0.
- Jaeger showed a cold redirect as one trace: EVALSHA (rate limit), HGET (miss), SQL query, EVALSHA + EVAL (cache populate), 7.98 ms in total. Screenshot: docs/images/jaeger-redirect-trace.png.
- Smoke test 13/13 with tracing on.

**Not run here:** Grafana itself (image not pullable), so the panels were not rendered visually.

**Tests:** new `TracingIT` (2): a cold redirect is one trace with Redis and SQL child spans, no stray background query spans, and no actuator spans. `./mvnw verify`: 72 tests, 0 failures (35 unit, 37 integration).

## 2026-12-22 — Fix: rate limiter bypassed the Redis circuit breaker

**Bug (reported while writing the interview guide, confirmed here):** `RateLimiter` called Redis on every redirect without the circuit breaker. Measured on main (417ad10) with the default `RATE_LIMIT_REDIRECT=600` and Redis shut down: 5 redirects at ~0.42 s, then **~0.21 s for every request after that**. The breaker opened, but only the cache lookup used it. The PR 6 measurement used `RATE_LIMIT_REDIRECT=0`, which hid this. Its "~10 ms" figure was wrong for default settings.

**Fix:** one `CircuitBreaker` bean shared by `LinkCache` and `RateLimiter` (ADR-013 updated). Same test after the fix: 2 at ~0.42 s, 1 at ~0.21 s, then 7–11 ms (12 requests).

**Tests:** new `RateLimiterTest.openCircuitSkipsRedisEntirely`, new `RedirectCacheIT.withRedisDownRedirectsStopWaitingOnceTheSharedBreakerOpens` (paused Redis container, default limits, average < 50 ms once open). `./mvnw verify`: 70 tests, 0 failures (35 unit, 35 integration).

**Docs fixed:** README and known-limitations no longer say deployment and the breaker are missing; architecture.md and ADR-011 describe the savepoint instead of per-event or `REQUIRES_NEW` transactions.
## 2026-12-22 — Live on Render + Neon

**Deployed:** https://redirectx-shu1.onrender.com (Render free web service + free Key Value, Singapore; Neon free Postgres, Singapore). Blueprint from `render.yaml` on main @ 417ad10. Render built the Dockerfile and the deploy went live about 2 minutes after the environment was saved.

**Checks actually run against the live site (from a browser on Logapriya's machine):**
- `/actuator/health` 200 UP; `/actuator/prometheus` 404.
- Register 201, create link 201 (1.19 s, first DB write after start), short URL uses the onrender.com host.
- 10 redirects: all 302; first 623 ms, then 90–181 ms (includes the network round trip from the client to Singapore).
- Unknown code 404, no token 401, disable 200 then redirect 410.
- 3 clicks on a new link → analytics summary showed `totalClicks: 3, uniqueVisitors: 1` within 8 s.
- Cold start after sleep: not measured yet.

## Project status

| Work package | Status | Evidence / remaining issue |
|---|---|---|
| WP1 Foundation: Boot 3.5 / Java 21, Flyway, compose, `.env.example`, CI, health | Verified | App starts, migrations V1–V2 apply, `/actuator/health` UP; CI workflow written (not yet run on GitHub) |
| WP1 Auth: register/login, BCrypt, JWT, owner-scoped APIs | Verified | `OwnershipIT` (4 tests), smoke test |
| WP1 Link CRUD + list filter/sort/pagination + React link screen | Verified | `OwnershipIT`, `RedirectCacheIT`, browser check |
| WP1 Base62 + DB uniqueness | Verified | `Base62Test`, `uq_links_short_code` |
| WP2 Collision-safe generation, bounded retry | Verified | `LinkCreationIT` (forced collisions, exhaustion → 503, 16-thread alias race → 1 winner) |
| WP2 Redirect semantics (302/404/410/400), URL validation | Verified | `RedirectServiceTest`, `UrlPolicyTest`, `RedirectCacheIT`, smoke test |
| WP2 Redis cache-aside, TTL, invalidation, outage fallback | Verified | `RedirectCacheIT` (stale-writer race, edit, expiry, dead Redis); live Redis shutdown test |
| WP2 Click capture, versioned event schema | Verified | `ClickEventCodecTest`, `AnalyticsPipelineIT` |
| WP3 Transactional outbox + publisher | Verified | `AnalyticsPipelineIT` (backoff on failure); live Kafka outage test |
| WP3 Kafka consumer, dedup, retry, DLT | Verified | `KafkaPipelineIT` (5 tests, real Kafka via Testcontainers) |
| WP3 Analytics APIs + React analytics view | Verified | `AnalyticsPipelineIT`, browser screenshots |
| WP3 Actuator metrics, structured logs | Implemented | Metrics checked via `/actuator/prometheus`; ECS JSON logging via `LOG_FORMAT=ecs` not exercised |
| WP3 Acceptance smoke test | Verified | `scripts/smoke-test.sh` 13/13 in Kafka mode, plus Redis/Kafka outage checks |
| P2 Testcontainers + failure tests | Verified | 52 tests pass with local Postgres/Redis stopped; see 2026-12-21 Phase 2 entry |
| P2 k6 warm/cold redirect benchmark | Verified | docs/performance.md |
| P2 analytics batching + outbox index | Verified | 55 tests pass; drain ~1,000 → ~12,200 events/s (docs/performance.md) |
| P2 rate limits, quota, abuse reports + moderation, audit, retention | Verified | `AbuseProtectionIT` (7), `RateLimiterTest` (2); browser check of moderation page; smoke test 13/13 |
| P2 Redis circuit breaker (shared by cache + rate limiter) | Verified | ADR-013; corrected 2026-12-22 |
| P2 Free-tier deployment | Verified | Live at https://redirectx-shu1.onrender.com |
| P2 OpenTelemetry traces, Prometheus/Grafana dashboard | Verified (Grafana not rendered here) | docs/observability.md, ADR-015 |

## 2026-12-21 — Phase 2: Testcontainers integration and failure tests

**Decision:** Logapriya chose to start RedirectX Phase 2 now and put the OrchestriX MVP on hold.

**Completed**
- Integration tests now start `postgres:16-alpine`, `redis:7-alpine` and `apache/kafka:3.9.1` via Testcontainers + `@ServiceConnection` (singleton containers, Kafka only for the classes that need it). CI no longer needs service containers.
- New tests:
  - `KafkaPipelineIT`: redirect → outbox → Kafka → consumer → aggregates; the same event delivered 3× is counted once; a poison message goes to `.DLT` with exception headers and does not block later events; a paused broker leaves a pending outbox row that drains after unpause; a stopped consumer resumes from its committed offset.
  - `AnalyticsPipelineIT`: crash between "delivered" and "marked published" → replay is deduplicated.
  - `RedirectCacheIT`: real Redis container paused → redirects fall back to Postgres, disable is honoured, the queued cache update lands after unpause, and Redis then holds DISABLED.

**Commands run and results**
- `./mvnw verify` → **52 tests, 0 failures** (28 unit + 24 integration), 48 s total. Re-run with the native Postgres and Redis stopped to prove the containers are used: all integration tests passed.

**k6 benchmark (same day):** warm cache 4,772 req/s, p95 19.3 ms; cold cache (50,000 misses) 2,467 req/s, p95 36.3 ms; 0 errors. Analytics drains at ~1,000 events/s, so a warm run built a ~250k-row outbox backlog (no drops). One flawed cold run (per-VU `__ITER` repeated codes) was found via the miss counter and discarded. Details: docs/performance.md.

**Analytics fix (same day):** batched set-based aggregation, Kafka batch listener (concurrency 3), outbox batch 500, V3 pending-only index, 24 h purge of published rows. Re-measuring exposed the outbox poll query scanning past published rows (159 ms/batch → 7 ms with the index). Drain ~12,200 events/s; backlog 0 right after a 4,669 req/s warm run. `./mvnw verify`: 55 tests, 0 failures.

**Abuse protection (same day):** V4 migration (users.role, abuse_reports, audit_events, click retention index). Redis fixed-window rate limits (fail open), per-user quota with row lock, public abuse reports, admin moderation API + dashboard page, audit log, 90-day raw click retention. `./mvnw verify`: 64 tests, 0 failures. Smoke test 13/13 with default limits.
- Bug found by the full test run: it hung. The outbox publisher held row locks while the aggregator waited for a second connection (REQUIRES_NEW), and that connection waited behind the publisher: a deadlock inside the app that PostgreSQL cannot see. Fixed by running the aggregator on the same connection under a JDBC savepoint, and by switching off scheduled jobs in tests.

**Redis circuit breaker (same day):** `CircuitBreaker` around every cache call (ADR-013), metric `redirectx_cache_circuit_open`. Run against the real app with Redis shut down: 5 redirects at ~0.21 s, then 20 averaging 0.0097 s, all 302 (run with `RATE_LIMIT_REDIRECT=0`; with default limits this did not hold, see the 2026-12-22 correction). After Redis restarted the circuit closed (gauge 1 → 0). Smoke test 13/13. `./mvnw verify`: 68 tests, 0 failures (34 unit, 34 integration).

**Free-tier deployment config (same day, Logapriya chose free tiers):** Dockerfile (dashboard bundled into the jar), `render.yaml` (Render web + Key Value), `prod` profile, Neon for PostgreSQL, CI job that builds the image, docs/deployment.md (ADR-014). Docker Hub was rate-limited from the build container, so the Dockerfile itself was not built here (CI builds it). Instead the same jar ran with `prod` in a container limited to 512 MB / 0.1 CPU: health UP after 154 s, 274 MB used, smoke test 13/13, dashboard served, `/actuator/prometheus` 404, health still UP with Redis stopped.

**Next:** Logapriya creates the Neon and Render accounts (docs/deployment.md), then we measure the live service.

## 2026-12-21 — Work packages 1–3 (MVP)

**Starting point:** repo had only a Spring Initializr skeleton (Boot 4.1, Java 17, package `com.logapriya.RedirectX`, Postgres-only compose).

**Completed**
- Moved to Boot 3.5.16 / Java 21 per spec (ADR-001), lowercase package.
- Backend modules: auth, link, redirect, analytics, common. Flyway V1 (users, links) and V2 (outbox, click_events, aggregates).
- React + TypeScript dashboard (Vite, no UI/chart libraries): login/register, create/list/filter/edit/disable/delete links, top links, per-link analytics (clicks over time with tooltip + table view, referrers, devices).
- Docs: README, DECISIONS (ADR-001…010), docs/architecture.md, docs/api-examples.md, docs/known-limitations.md. GitHub Actions CI. `scripts/smoke-test.sh`.

**Commands actually run and results** (Linux container: JDK 21.0.13, Maven 3.9.11, Node 22, Postgres 16, Redis 7, Kafka 3.9.1 KRaft)
- `./mvnw verify` → **45 tests, 0 failures, 0 errors** (28 unit via surefire, 17 integration via failsafe).
- `cd frontend && npm run build` → success (tsc + vite).
- `scripts/smoke-test.sh` with `ANALYTICS_TRANSPORT=kafka` → **13 passed, 0 failed**.
- Redis stopped while app running: redirects stayed 302 (~0.21 s each, the client timeout); disabling a link during the outage still returned 410; the queued cache update was applied after Redis restarted (`pending_invalidations` 1 → 0).
- Kafka stopped: redirects stayed 302 (~4–10 ms); `redirectx_outbox_backlog` = 4; after restart backlog drained to 0 and all 4 clicks were aggregated (~8 s).
- Poison message produced to the topic → landed in `redirectx.click-events.v1.DLT` with exception headers.

**Bugs found and fixed during verification**
- Outbox backlog gauge only refreshed after a poll finished, so it read 0 while Kafka was down → now also refreshed before publishing.
- A down broker made each row in a batch wait out its own send timeout → the batch now stops at the first failure.

**Blockers:** none. Docker was not available in the build container, so `docker-compose.yml` (now with Redis and an optional Kafka profile) has not been started here; services were run natively instead.

**Next:** run CI on GitHub, then Phase 2 per the one-month plan. Highest value first: Testcontainers (incl. Kafka) integration tests → k6 warm/cold redirect benchmark → rate limits/quotas + abuse reports.
