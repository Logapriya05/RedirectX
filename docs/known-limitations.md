# Known limitations (honest list)

## Not implemented yet (Phase 2)
- Admin management UI (admins are promoted with SQL).
- Domain allow/deny lists and safe-browsing checks for destinations (only scheme, userinfo, and self-loop are checked).
- Re-enabling a disabled link (spec lists disable only).
- Resilience4j (a small hand-rolled breaker is used instead, ADR-013).
- Refresh tokens / token revocation; frontend stores the JWT in `localStorage`.

## Known trade-offs and edge cases
- **Rate limits are fixed-window** (per minute/hour): a client can burst up to 2× the limit across a window boundary. They **fail open** when Redis is down. Per-IP limits treat users behind one NAT as one client.
- **Role changes apply at next login** (the role is a JWT claim; tokens live 2 h).
- **Click loss window:** clicks sit in an in-memory queue (≤ 10 000) before reaching the outbox. A JVM crash loses them; a full queue drops new clicks (counted in `redirectx_clicks_dropped_total`). See ADR-005.
- **Stale cache after crash during a Redis outage:** a failed post-commit cache update is retried in memory only. If the app also restarts before Redis recovers, the stale entry can survive until its TTL (≤ `CACHE_MAX_TTL`, default 1 h). Expiry is still enforced on every hit.
- **Redis outage:** the first few redirects after Redis goes down wait out the 200 ms timeout (measured with default settings: 2 at ~0.42 s, 1 at ~0.21 s). Then the shared circuit breaker opens and redirects skip Redis entirely (~7–11 ms each, served from PostgreSQL). While it is open, **rate limits are not enforced** (fail open). Every 5 s one call probes Redis, and a failed probe costs that one request ~200 ms. The breaker state is per app instance.
- **No negative caching:** requests for unknown codes always reach PostgreSQL; the per-IP redirect limit bounds this per client.
- **Miss coalescing is per instance:** concurrent misses on one code share a single PostgreSQL query inside one app instance (ADR-016); N instances can still issue N queries.
- **DB partition:** uncached redirects fail with 503 after ~4 s (pool + socket timeouts), not instantly. Clicks captured during a DB outage are retried 3× and then dropped (counted).
- **DLQ replay is a manual console procedure** (docs/runbook.md), run by hand against Kafka 3.9.1 and covered in CI by `KafkaPipelineIT.dbOutageDeadLettersOnlyTheFailingEventAndReplayCountsItOnce`.
- **Outbox publisher holds row locks while sending** (bounded by Kafka timeouts, ~10 s). Fine for one or a few instances.
- **Consumer restart delay:** after the app is killed without a clean shutdown, Kafka waits for the old member's session timeout (45 s) before reassigning its partitions, so analytics lag during that window. Nothing is lost.
- **Unique visitors** over a range is a sum of daily uniques.
- **Device classification** is a small regex heuristic; `curl`/`wget` and HTTP libraries count as `bot`.
- **Client IP** is `request.getRemoteAddr()`. The `prod` profile sets `server.forward-headers-strategy=native`, so the client IP is taken from `X-Forwarded-For` only when the request comes through a private-range proxy.
- **Ephemeral secrets:** if `JWT_SECRET` / `VISITOR_HASH_SECRET` are unset, random keys are generated per start (logged as WARN). The `prod` profile refuses to start without them.

## Free-tier deployment (docs/deployment.md)
- **Cold start is about 2–3 minutes** after the Render service has slept (15 min idle): JVM startup on 0.1 CPU took about 154 s in a local test with the same limits. The first redirect after idle is that slow too.
- **Render Key Value is in-memory only:** a restart empties the cache and resets rate-limit counters. The cache refills from PostgreSQL on the next lookups.
- **Single instance:** Neon's free plan has 100 CU-hours a month and Render's free plan has 750 instance hours per workspace, and other free services in the same workspace share those hours.
- **Metrics are not public** in the `prod` profile (only `/actuator/health`); there's no hosted Prometheus/Grafana on the free plan.
- **Tracing is local only and off by default**; the click analytics pipeline is not linked to the redirect's trace (no `traceparent` in the outbox). See docs/observability.md.
