# Performance measurements

Two rounds: the **baseline** (MVP code) and **after the analytics fix** (batched aggregation + outbox index, see below).

Measured 2026-12-21. These numbers describe **one machine**, not a production deployment; they are
useful for comparing warm and cold cache paths and for spotting bottlenecks, not as a capacity claim.

## Environment

| Item | Value |
|---|---|
| Host | Linux cloud container, 4 vCPU (Intel Xeon @ 2.10 GHz), 15 GB RAM |
| Co-located | App, PostgreSQL, Redis **and the k6 load generator all on the same 4 vCPUs** (they compete for CPU) |
| App | Spring Boot 3.5 jar, JDK 21.0.13, `-Xmx1g`, Hikari pool 20, `ANALYTICS_TRANSPORT=local` |
| PostgreSQL | 16.15, default config, native (not Docker) |
| Redis | 7.0.15, native, default config |
| Load tool | k6 v2.4.0 (`grafana/k6` Docker image, host network) |
| Dataset | 50,000 active links (`loadtest/seed.sql`) |

## Method

- Script: [`loadtest/redirect.js`](../loadtest/redirect.js). Every request is `GET /r/{code}` with redirects disabled; a check requires status 302.
- JIT warm-up: a 20 s warm run before measuring (discarded).
- **Warm cache:** 50 VUs, 60 s, random code among 100 codes pre-loaded into Redis. Analytics outbox empty at start.
- **Cold cache:** `redis-cli FLUSHDB`, then 50,000 distinct codes requested exactly once each by 50 VUs, so every request is a Redis miss + PostgreSQL lookup + cache populate. Confirmed via the `redirectx_cache_requests_total{result="miss"}` counter (+50,000). Analytics outbox empty at start.
- Click capture runs on every redirect in both scenarios (it is part of the real path).

## Baseline results (MVP code, k6 end-of-test summary)

| Scenario | Requests | Throughput | p50 | p90 | p95 | p99 | max | Errors |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Warm cache (100 hot codes) | 286,754 | 4,772 req/s | 9.43 ms | 16.15 ms | 19.28 ms | 29.31 ms | 105.66 ms | 0.00 % |
| Cold cache (50,000 misses) | 50,000 | 2,467 req/s | 18.52 ms | 30.97 ms | 36.27 ms | 50.16 ms | 111.25 ms | 0.00 % |

The raw JSON summaries were not saved (the k6 container could not write to the mounted folder);
the values above are copied from k6's console summary. Re-running with `--summary-export` as shown
below (with a writable folder) produces the JSON.

Latencies include queueing on a CPU-saturated host (50 concurrent VUs and the load generator on 4 vCPUs), so absolute values are pessimistic; the warm/cold ratio (~2× throughput, ~2× p95) is the meaningful comparison.

## Findings

1. **Analytics processing is the bottleneck, not redirects.** The local transport aggregated about **1,000 events/s** (measured as outbox drain rate: 30,000 rows in 30 s, one PostgreSQL backend at ~82 % CPU). During the warm run, redirects produced ~4,770 clicks/s, so the outbox grew to ~250,000 pending rows and took several minutes to drain afterwards. As designed, redirects were unaffected and **no clicks were dropped** (`redirectx_clicks_dropped_total` = 0): the backlog is durable in PostgreSQL.
   Fixed: see "After the analytics fix" below.
2. **A first measurement was wrong and was discarded.** The first cold run used k6's `__ITER`, which is per-VU, so VUs repeated each other's codes and only 2,256 of 10,000 requests were misses. The script now uses `exec.scenario.iterationInTest`. Another cold run that overlapped with a draining outbox backlog measured p95 74 ms; the table uses the run with an idle backlog.
3. **Redis outage** (from the functional test, not k6): each redirect used to wait out the 200 ms Redis timeout before falling back, ~0.21 s per request. The shared circuit breaker (ADR-013) now skips Redis after a few failures, ~7–11 ms per redirect.

## After the analytics fix

Changes: batched aggregation (one multi-row dedup insert + one upsert per link/day/hour/referrer per batch,
ADR-011), outbox batch size 100 → 500, and **migration V3**: a partial index on `outbox_events(id) WHERE
published_at IS NULL`. The re-measurement exposed that the poll query had been using the primary key and
filtering out every published row: `EXPLAIN ANALYZE` showed **159 ms per 100-row batch** with 527k published
rows, which capped drain at ~540–1,000 events/s and got worse as rows accumulated. With the index: **7 ms per
500-row batch**. A retention job now deletes published rows older than 24 h.

| Metric (same machine and method) | Baseline | After |
|---|---:|---:|
| Outbox drain rate, ~250k-row backlog | ~1,000 events/s (later 540/s as published rows grew) | **~12,200 events/s** |
| Outbox backlog right after the 60 s warm run | ~250,000 rows | **0** |
| Warm cache throughput / p95 | 4,772 req/s / 19.28 ms | 4,669 req/s / 20.84 ms |
| Cold cache throughput / p95 (runs 2 and 3) | 2,467 req/s / 36.27 ms | 2,807 req/s / 31.55 ms; 2,881 req/s / 31.46 ms |

Cold run 1, started straight after the warm run, measured 1,755 req/s / p95 67.7 ms. It followed ~280k
fresh writes from the warm run, which probably triggered PostgreSQL background work (autovacuum or a
checkpoint); that cause was not confirmed. All three cold runs are reported; none were dropped.

Warm throughput is about the same as the baseline even though analytics now does all its work during the
run instead of building up a backlog. Both share the same 4 vCPUs.

## Reproduce

```bash
docker compose up -d
./mvnw -q package -DskipTests && RATE_LIMIT_REDIRECT=0 DB_POOL_SIZE=20 java -Xmx1g -jar target/redirectx-0.0.1-SNAPSHOT.jar &
# RATE_LIMIT_REDIRECT=0: all k6 traffic comes from one IP and would otherwise be limited to 600/min
psql postgresql://postgres:postgres@localhost:5432/redirectx -f loadtest/seed.sql
K="docker run --rm --network host -u $(id -u) -v $PWD/loadtest:/scripts grafana/k6 run"
$K -e SCENARIO=warm --duration 20s /scripts/redirect.js          # JIT warm-up, ignore
$K -e SCENARIO=warm --summary-export=/scripts/warm.json /scripts/redirect.js
docker compose exec redis redis-cli FLUSHDB
$K -e SCENARIO=cold --summary-export=/scripts/cold.json /scripts/redirect.js
```

On Windows/Docker Desktop, replace `--network host` with `-e BASE_URL=http://host.docker.internal:8080`.
**This is CPU-heavy: close other apps, and expect the laptop to be busy for ~3 minutes plus the outbox drain.**
