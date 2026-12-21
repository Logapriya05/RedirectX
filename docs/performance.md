# Performance measurements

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

## Results (k6 end-of-test summary)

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
   Likely fixes (not yet done): aggregate a whole batch in memory and write one upsert per (link, day) instead of one per event; run the Kafka consumer with concurrency = partition count.
2. **A first measurement was wrong and was discarded.** The first cold run used k6's `__ITER`, which is per-VU, so VUs repeated each other's codes and only 2,256 of 10,000 requests were misses. The script now uses `exec.scenario.iterationInTest`. Another cold run that overlapped with a draining outbox backlog measured p95 74 ms; the table uses the run with an idle backlog.
3. **Redis outage** (from the functional test, not k6): each redirect waits out the 200 ms Redis timeout before falling back, ~0.21 s per request. A circuit breaker would remove that.

## Reproduce

```bash
docker compose up -d
./mvnw -q package -DskipTests && DB_POOL_SIZE=20 java -Xmx1g -jar target/redirectx-0.0.1-SNAPSHOT.jar &
psql postgresql://postgres:postgres@localhost:5432/redirectx -f loadtest/seed.sql
K="docker run --rm --network host -u $(id -u) -v $PWD/loadtest:/scripts grafana/k6 run"
$K -e SCENARIO=warm --duration 20s /scripts/redirect.js          # JIT warm-up, ignore
$K -e SCENARIO=warm --summary-export=/scripts/warm.json /scripts/redirect.js
docker compose exec redis redis-cli FLUSHDB
$K -e SCENARIO=cold --summary-export=/scripts/cold.json /scripts/redirect.js
```

On Windows/Docker Desktop, replace `--network host` with `-e BASE_URL=http://host.docker.internal:8080`.
**This is CPU-heavy: close other apps, and expect the laptop to be busy for ~3 minutes plus the outbox drain.**
