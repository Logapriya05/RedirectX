# Daily log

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
| WP3 Kafka consumer, dedup, retry, DLT | Verified manually | Live Kafka 3.9.1: lag 0, poison → `.DLT`; dedup covered by `AnalyticsPipelineIT`. No automated Kafka test yet |
| WP3 Analytics APIs + React analytics view | Verified | `AnalyticsPipelineIT`, browser screenshots |
| WP3 Actuator metrics, structured logs | Implemented | Metrics checked via `/actuator/prometheus`; ECS JSON logging via `LOG_FORMAT=ecs` not exercised |
| WP3 Acceptance smoke test | Verified | `scripts/smoke-test.sh` 13/13 in Kafka mode, plus Redis/Kafka outage checks |
| Phase 2 items | Not started | See docs/known-limitations.md |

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
