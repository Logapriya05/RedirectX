<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/logo-dark.svg">
    <img src="docs/brand/logo-light.svg" alt="RedirectX: Shorten. Share. Connect." height="90">
  </picture>
</h1>

A URL shortener and link-management dashboard built to demonstrate backend correctness:
collision-safe short codes, owner-scoped security, Redis cache-aside redirects that degrade
gracefully, and click analytics delivered through a transactional outbox to an idempotent
consumer, so analytics never slows down or breaks a redirect.

> Status: **MVP (work packages 1–3) implemented and tested locally.** Not production-ready.
> See [docs/known-limitations.md](docs/known-limitations.md) and the status table in [DAILY_LOG.md](DAILY_LOG.md).

![Home page, dark theme](docs/screenshots/home.png)
![Home page, light theme](docs/screenshots/home-light.png)
![Links page](docs/screenshots/links.png)
![Analytics page](docs/screenshots/analytics.png)

Screenshots use local sample data. More in [docs/screenshots](docs/screenshots); logo files are in [docs/brand](docs/brand).

## Architecture (short)

```
React dashboard ──> /api/v1/** (JWT) ──> LinkService ──> PostgreSQL (links)        [source of truth]
                                              └── after commit ──> Redis (versioned cache entry)

Browser ──> GET /r/{code} ──> Redis ──miss/error──> PostgreSQL ──> 302 / 404 / 410
                  └── non-blocking enqueue ──> writer thread ──> outbox_events
                                                                     │ OutboxPublisher (poll, SKIP LOCKED)
                                                 ANALYTICS_TRANSPORT=kafka ──> Kafka ──> consumer ─┐
                                                 ANALYTICS_TRANSPORT=local ──────────────────────> ClickAggregator
                                                                     (dedup by event_id, upsert daily/hourly/referrer stats)
Dashboard ──> /api/v1/links/{id}/analytics/** ──> pre-aggregated tables only
```

Details: [docs/architecture.md](docs/architecture.md) · decisions: [DECISIONS.md](DECISIONS.md) ·
API: [docs/api-examples.md](docs/api-examples.md), OpenAPI spec [docs/openapi.json](docs/openapi.json) (live Swagger UI at
http://localhost:8080/swagger-ui.html when running locally) · runbook: [docs/runbook.md](docs/runbook.md) ·
checklist evidence: [docs/completion-matrix.md](docs/completion-matrix.md) · external review: [docs/review-response.md](docs/review-response.md)

## Stack

Java 21 · Spring Boot 3.5 (Web, Security + OAuth2 resource server for JWT, Data JPA, Data Redis,
Actuator, Kafka) · PostgreSQL 16 + Flyway · Redis 7 · Apache Kafka 3.9 (optional) ·
React 19 + TypeScript + Vite (no UI/chart libraries) · Maven · GitHub Actions.

## Prerequisites

- JDK 21, Node 22+, Docker Desktop (WSL2 on Windows).
- RAM: Postgres + Redis need ~150 MB. Kafka adds ~600 MB; it is optional.

## Run locally

```bash
# 1. Dependencies (from the repo root)
docker compose up -d                       # postgres + redis
# docker compose --profile kafka up -d     # optional: also Kafka

# 2. Config: copy the template and fill in two long random secrets
cp .env.example .env                       # Windows PowerShell: Copy-Item .env.example .env

# 3. Backend on :8080 (Flyway creates the schema on first start)
#    macOS/Linux:
set -a; source .env; set +a; ./mvnw spring-boot:run
#    Windows PowerShell: set the variables from .env, then  .\mvnw.cmd spring-boot:run

# 4. Frontend on :5173 (proxies /api to :8080)
cd frontend && npm install && npm run dev
```

Open http://localhost:5173, register, create a link, open its `/r/{code}` URL, then view Analytics.

To use Kafka instead of the in-process worker, set `ANALYTICS_TRANSPORT=kafka` and start the
`kafka` compose profile. Topics `redirectx.click-events.v1` (3 partitions) and `.DLT` are created
on startup.

Stop: `Ctrl+C` the backend and frontend, then `docker compose --profile kafka down`
(add `-v` to also delete the database volume).

## Tests

```bash
./mvnw test      # unit tests only, no Docker needed
./mvnw verify    # unit + integration tests; Docker must be running (Testcontainers starts Postgres, Redis, Kafka)
```

Integration tests reuse one container of each kind per run (~1 GB RAM while Kafka tests run).
CI runs the same `./mvnw verify` and builds the frontend.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/redirectx`, `postgres`, `postgres` | PostgreSQL |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_TIMEOUT` | `localhost`, `6379`, `200ms` | Redis; the timeout bounds every redirect-path cache call |
| `JWT_SECRET` | *(empty → random per start, with a warning)* | HS256 key, ≥ 32 bytes |
| `JWT_TTL` | `PT2H` | Access-token lifetime |
| `VISITOR_HASH_SECRET` | *(empty → random per start)* | HMAC key for privacy-preserving visitor keys |
| `ANALYTICS_TRANSPORT` | `local` | `local` (no broker) or `kafka` |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `CACHE_MAX_TTL` | `PT1H` | Upper bound on a cache entry's life |
| `CACHE_BREAKER_FAILURES` / `CACHE_BREAKER_OPEN_FOR` | `5`, `PT5S` | Circuit breaker: after N consecutive Redis failures, skip Redis for this long (`0` disables) |
| `APP_PUBLIC_BASE_URL` | `http://localhost:8080` | Used to build short URLs and block redirect loops |
| `APP_CORS_ORIGINS` | `http://localhost:5173` | Allowed browser origins |
| `LOG_FORMAT` | *(plain)* | `ecs` or `logstash` for structured JSON logs |
| `RATE_LIMIT_LINK_CREATE` | `30` | Link creations per user per minute (0 = off) |
| `RATE_LIMIT_AUTH` | `20` | Login + register attempts per IP per minute |
| `RATE_LIMIT_REDIRECT` | `600` | Redirects per IP per minute (set `0` for load tests) |
| `RATE_LIMIT_ABUSE_REPORT` | `10` | Abuse reports per IP per hour |
| `QUOTA_MAX_LINKS` | `1000` | Non-deleted links per user |
| `CLICK_RAW_RETENTION` | `P90D` | Raw click rows and visitor keys older than this are deleted daily (aggregates kept) |

## Deploy (free tier)

**Live demo:** https://redirectx-shu1.onrender.com (free plan: the first visit after 15 min idle takes a while to wake up).

Render (app + Key Value) plus Neon (PostgreSQL), $0. The step-by-step guide and the measured startup and memory on a 512 MB / 0.1 CPU limit are in [docs/deployment.md](docs/deployment.md).

## Abuse handling and admins

- **Acceptable use:** RedirectX must not be used for phishing, malware, spam or illegal content. Controls: http/https
  destinations only (no `javascript:`/`data:`, no credentials in the URL, no loops to itself), per-user rate limits and
  quotas, a public report form, admin moderation that disables a link for everyone (410), and an audit trail. There is
  no automatic malicious-URL scanning (see known limitations).
- Anyone can report a link from the **Report an abusive link** button on the sign-in page (`/#report`), or with
  `POST /api/v1/abuse-reports` with `{"shortCode","reason","details"}` (reasons: PHISHING, MALWARE, SPAM, ILLEGAL, OTHER).
- Admins see a **Moderation** page in the dashboard (or `GET /api/v1/admin/abuse-reports`) and can disable the link or dismiss the report. Every admin action is written to `audit_events`.
- There is no API to become an admin. Promote an account in the database, then log in again:
  `docker compose exec postgres psql -U postgres -d redirectx -c "UPDATE users SET role='ADMIN' WHERE email='you@example.com'"`

## Observability

**Local dashboard and traces:** `docker compose --profile observability up -d`, then run the app with `TRACING_ENABLED=true`. This gives Grafana (the RedirectX dashboard) on :3000, Jaeger traces on :16686 and Prometheus on :9090. The guide and an example trace are in [docs/observability.md](docs/observability.md).

`/actuator/health` (with liveness/readiness), `/actuator/prometheus`. Custom metrics:
`redirectx_redirect_seconds{outcome}` (histogram), `redirectx_cache_requests_total{result=hit|miss|error|skipped}`, `redirectx_cache_circuit_open`,
`redirectx_cache_pending_invalidations`, `redirectx_clicks_captured_total`, `redirectx_clicks_dropped_total`,
`redirectx_clicks_capture_queue`, `redirectx_outbox_backlog`, `redirectx_outbox_oldest_pending_age_seconds`,
`redirectx_outbox_dead`, `redirectx_outbox_publish_failures_total`, `redirectx_analytics_events_total{result=applied|duplicate}`,
`redirectx_shortcode_collisions_total`, `redirectx_ratelimit_rejected_total{bucket}`, `redirectx_ratelimit_errors_total{bucket}`. Kafka consumer lag: `kafka-consumer-groups.sh --describe --group redirectx-analytics`.

## Performance

Local k6 run (4 vCPU, everything on one host): warm cache 4,772 req/s, p95 19.3 ms; cold cache 2,467 req/s, p95 36.3 ms.
Method, caveats and the analytics-throughput finding: [docs/performance.md](docs/performance.md).

## Limitations

Live on free tiers (Render + Neon). Free-plan cold start and other limits are listed in the file below.
Full list: [docs/known-limitations.md](docs/known-limitations.md).
