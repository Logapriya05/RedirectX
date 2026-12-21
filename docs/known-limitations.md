# Known limitations (honest list)

## Not implemented yet (Phase 2)
- Rate limiting on link creation and redirects; per-user quotas.
- Abuse reports (`POST /api/v1/abuse-reports`), admin role and moderation; `abuse_reports` / `audit_events` tables.
- Domain allow/deny lists and safe-browsing checks for destinations (only scheme, userinfo, and self-loop are checked).
- Raw click retention job (`click_events` grows without bound; aggregates are what the dashboard reads).
- Testcontainers-based tests (integration tests currently need a local Postgres + Redis).
- Kafka integration tests (the Kafka path was verified manually; see DAILY_LOG.md).
- k6 load tests. **No performance numbers have been measured or published.**
- Re-enabling a disabled link (spec lists disable only).
- Deployment, OpenTelemetry tracing, Grafana dashboards, Resilience4j.
- Refresh tokens / token revocation; frontend stores the JWT in `localStorage`.

## Known trade-offs and edge cases
- **Click loss window:** clicks sit in an in-memory queue (≤ 10 000) before reaching the outbox. A JVM crash loses them; a full queue drops new clicks (counted in `redirectx_clicks_dropped_total`). See ADR-005.
- **Stale cache after crash during a Redis outage:** a failed post-commit cache update is retried in memory only. If the app also restarts before Redis recovers, the stale entry can survive until its TTL (≤ `CACHE_MAX_TTL`, default 1 h). Expiry is still enforced on every hit.
- **Redis outage costs ~200 ms per redirect:** every request still tries Redis and waits out the timeout before falling back (measured locally: ~0.21 s vs ~5 ms). A circuit breaker (Resilience4j) would skip Redis while it is down; Phase 2.
- **No negative caching:** requests for unknown codes always reach PostgreSQL (cache-penetration risk until rate limits exist).
- **No stampede protection:** concurrent misses on a hot key all query PostgreSQL once each.
- **Outbox publisher holds row locks while sending** (bounded by Kafka timeouts, ~10 s). Fine for one or a few instances.
- **Consumer restart delay:** after the app is killed without a clean shutdown, Kafka waits for the old member's session timeout (45 s) before reassigning its partitions, so analytics lag during that window. Nothing is lost.
- **Unique visitors** over a range is a sum of daily uniques.
- **Device classification** is a small regex heuristic; `curl`/`wget` and HTTP libraries count as `bot`.
- **Client IP** is `request.getRemoteAddr()`; behind a proxy, configure `server.forward-headers-strategy` before trusting `X-Forwarded-For`.
- **Ephemeral secrets:** if `JWT_SECRET` / `VISITOR_HASH_SECRET` are unset, random keys are generated per start (logged as WARN). Production must set them.
