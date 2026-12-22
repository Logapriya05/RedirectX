# Architecture

A modular monolith: one Spring Boot process, packages as module boundaries. Kafka is the only
optional external hop.

## Components

```
┌──────────── React + TS (Vite) ────────────┐
│ AuthForm · LinksPage · TopLinks · AnalyticsPage (BarChart, BreakdownList) │
└───────────────────────┬───────────────────┘
                        │ /api/v1/**  (Bearer JWT)
┌───────────────────────▼──────────────── Spring Boot ─────────────────────────────────┐
│ auth       SecurityConfig, JwtService, AuthService/Controller, CurrentUser            │
│ link       LinkController → LinkService ─(tx per attempt)→ LinkRepository             │
│            ShortCodeGenerator(SecureRandom+Base62), UrlPolicy, LinkChangedEvent      │
│ redirect   RedirectController → RedirectService → LinkCache (Redis, Lua CAS)          │
│            LinkCacheSync (@TransactionalEventListener AFTER_COMMIT)                   │
│ analytics  ClickCaptureService (queue + writer thread) → outbox_events               │
│            OutboxPublisher (@Scheduled, SKIP LOCKED) → ClickEventTransport            │
│               ├ LocalClickEventTransport ───────────────┐                           │
│               └ KafkaClickEventTransport → Kafka → KafkaClickConsumer ─┤              │
│            ClickAggregator (idempotent upserts) ◄────────────────────┘              │
│            AnalyticsService/Controller (reads aggregates only)                       │
│ common     AppProperties, GlobalExceptionHandler (Problem Details), ClockConfig       │
└──────────────┬──────────────────────────┬───────────────────────┬────────────────────┘
          PostgreSQL 16              Redis 7             Kafka 3.9 (optional)
```

## Diagrams

GitHub renders these Mermaid blocks. The ER diagram is written from migrations `V1`–`V4`
(Hibernate `ddl-auto=validate` fails at startup if the entities and the schema disagree).

### Redirect sequence

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser
    participant R as RedirectController
    participant L as RateLimiter / LinkCache
    participant Redis
    participant PG as PostgreSQL
    participant Q as Click queue
    B->>R: GET /r/{code}
    R->>R: regex check (bad format → 400, no I/O)
    R->>L: rate limit + cache lookup
    alt circuit open (Redis failing)
        L-->>R: skipped, no Redis call
    else
        L->>Redis: EVALSHA (rate) + HGET link:v1:{code} (200 ms timeout)
        Redis-->>L: hit / miss / error
    end
    opt miss or error
        L->>PG: SELECT by short_code (single-flight per code)
        PG-->>L: row (or 503 if DB unreachable)
        L->>Redis: Lua CAS populate (miss only, TTL ≤ expiry)
    end
    R->>R: decide: DELETED 404 · DISABLED/expired 410 · else 302
    R-)Q: offer(ClickEvent) (non-blocking, drops if full)
    R-->>B: 302 Location, Cache-Control: no-store
```

### Click event flow

```mermaid
flowchart LR
    Q[Bounded click queue] -->|writer thread, batch INSERT| O[(outbox_events)]
    O -->|OutboxPublisher every 1 s<br/>FOR UPDATE SKIP LOCKED| T{transport}
    T -->|local| A[ClickAggregator]
    T -->|kafka, wait for ack| K[[redirectx.click-events.v1<br/>key = link id, 3 partitions]]
    K -->|group redirectx-analytics| C[KafkaClickConsumer]
    C --> A
    C -->|poison or 3 retries| D[[.DLT]]
    O -->|failure: backoff + jitter, attempts++| O
    O -->|attempts ≥ 10: dead| X[admin GET /api/v1/admin/outbox<br/>POST requeue-dead]
    A -->|ON CONFLICT event_id DO NOTHING| CE[(click_events)]
    A -->|upsert counters| S[(daily / hourly / referrer stats<br/>link_daily_visitors)]
    S --> API[Analytics API → React dashboard]
```

### ER diagram

```mermaid
erDiagram
    users ||--o{ links : owns
    users ||--o{ abuse_reports : "reports (nullable)"
    users ||--o{ audit_events : acts
    links ||--o{ click_events : ""
    links ||--o{ link_daily_stats : ""
    links ||--o{ link_hourly_stats : ""
    links ||--o{ link_referrer_daily_stats : ""
    links ||--o{ link_daily_visitors : ""
    links ||--o{ abuse_reports : ""
    links ||--o{ audit_events : "nullable"
    users { bigint id PK
        varchar email "unique lower(email)"
        varchar password_hash
        varchar status
        varchar role "USER | ADMIN" }
    links { bigint id PK
        bigint owner_id FK
        varchar short_code UK
        varchar destination_url
        boolean custom_alias
        varchar status "ACTIVE | DISABLED | DELETED"
        timestamptz expires_at
        bigint version }
    outbox_events { bigint id PK
        uuid event_id UK
        varchar aggregate_id "link id"
        varchar event_type
        text payload
        timestamptz published_at
        int attempts
        timestamptz next_attempt_at
        varchar last_error }
    click_events { bigint id PK
        uuid event_id UK "dedup"
        bigint link_id FK
        timestamptz occurred_at
        varchar referrer_domain
        varchar device_category
        varchar visitor_key "daily HMAC" }
    link_daily_stats { bigint link_id PK
        date stat_date PK
        bigint total_clicks
        bigint unique_visitors }
    link_hourly_stats { bigint link_id PK
        timestamptz stat_hour PK
        bigint total_clicks }
    link_referrer_daily_stats { bigint link_id PK
        date stat_date PK
        varchar referrer_domain PK
        bigint clicks }
    link_daily_visitors { bigint link_id PK
        date stat_date PK
        varchar visitor_key PK }
    abuse_reports { bigint id PK
        bigint link_id FK
        bigint reporter_id FK
        varchar reason
        varchar status
        varchar resolution }
    audit_events { bigint id PK
        bigint actor_id FK
        varchar action
        bigint link_id FK
        text metadata }
```

`outbox_events.aggregate_id` holds the link id as text and has no foreign key on purpose: the outbox must accept
an event even if the link is being deleted, and a bad id is caught later (FK on `click_events`) and parked.

## Data model (Flyway)

- **V1** `users` (unique `lower(email)`), `links` (`UNIQUE short_code`, FK owner, `CHECK status`, `version`, index `(owner_id, created_at DESC)`).
- **V2** `outbox_events` (unique `event_id`, partial index on pending rows), `click_events` (unique `event_id` = dedup record), `link_daily_stats` PK `(link_id, stat_date)`, `link_hourly_stats` PK `(link_id, stat_hour)`, `link_referrer_daily_stats` PK `(link_id, stat_date, referrer_domain)`, `link_daily_visitors` PK `(link_id, stat_date, visitor_key)`.

Hibernate runs with `ddl-auto=validate`; Flyway owns the schema.

## Key flows

### Create link
1. Validate URL (http/https only, host required, no userinfo, not our own host) and alias (pattern, reserved words).
2. Loop up to 5 times: new candidate → `TransactionTemplate` → `saveAndFlush`. A `uq_links_short_code` violation rolls back that attempt only and loops (alias: immediate 409).
3. Return DTO (entities are never serialised).

### Redirect `GET /r/{code}`
1. Regex check → 400 without touching Redis or the DB.
2. `HGET link:v1:{code} data` (200 ms timeout). Hit → use it. Miss → DB (concurrent misses on one code share a single query), then populate via Lua CAS with TTL ≤ time to expiry. Error → DB only.
3. Decide: DELETED → 404, DISABLED → 410, expired (checked against now, even on hit) → 410, else 302 + `no-store`.
4. On 302 only: build a `ClickEvent` and `offer()` it to the bounded queue. Return immediately.

### Edit / disable / delete
1. Ownership-checked load → mutate → `saveAndFlush` (bumps `@Version`, optimistic lock → 409 on concurrent edit).
2. Publish `LinkChangedEvent`; after commit, `LinkCacheSync` writes the new state with the new version. An older in-flight populate cannot overwrite it.

### Click → dashboard
1. Writer thread drains the queue, batch-inserts into `outbox_events`.
2. `OutboxPublisher` (every 1 s): lock a batch with `FOR UPDATE SKIP LOCKED`, send each, mark `published_at` after ack; failure → backoff and stop the batch.
3. Kafka mode: topic `redirectx.click-events.v1`, key = link id, 3 partitions, consumer group `redirectx-analytics`, 3 retries then `.DLT`.
4. `ClickAggregator`, one transaction: insert raw click (`ON CONFLICT (event_id) DO NOTHING`); if new, insert visitor row, upsert daily/hourly/referrer counters.
5. Dashboard endpoints read only the aggregate tables, after an ownership check.

## Transaction boundaries
- Link creation: one transaction **per attempt** (a failed INSERT poisons a JPA transaction).
- Link mutation: one transaction; cache write strictly after commit.
- Outbox publishing: one transaction per batch (row locks held while sending).
- Aggregation: one batch at a time, under a JDBC savepoint on the caller's connection (dedup + all counters atomically). A failed batch rolls back to the savepoint and is retried event by event.

## Failure matrix

What happens when each dependency fails, how you notice, what users see, how it recovers, and which test proves it.
The operator steps are in [runbook.md](runbook.md).

| Failure | Detection | User impact | Recovery | Test |
|---|---|---|---|---|
| Redis down / slow | `redirectx_cache_circuit_open` = 1, `cache_requests{result=error\|skipped}` | None functionally; misses served from PostgreSQL. First 5 requests pay the 200 ms timeout, then ~10 ms | Automatic: breaker half-opens every 5 s; queued cache updates retried every 2 s | `RedirectCacheIT.withRedisDownRedirectsStopWaitingOnceTheSharedBreakerOpens`, `realRedisPauseFallsBackAndAppliesQueuedInvalidationOnRecovery`, `RateLimiterTest.openCircuitSkipsRedisEntirely` |
| PostgreSQL unreachable | 503 `storage_unavailable` in logs (with `X-Request-Id`), Hikari errors | Cached links keep redirecting; uncached ones get 503 within ~4 s (pool + socket timeouts); dashboard/API 503 | Automatic: broken connections evicted, next request reconnects | `DatabaseOutageIT` (pauses the container) |
| Kafka down | `redirectx_outbox_backlog` and `oldest_pending_age_seconds` grow, `publish_failures` rate > 0 | None for redirects; analytics go stale | Automatic drain with backoff + jitter; rows past 10 attempts park as dead → requeue | `KafkaPipelineIT.brokerOutageLeavesRecoverableBacklogNotLoss` |
| Outbox rows stuck (dead) | `redirectx_outbox_dead` > 0, `GET /api/v1/admin/outbox` shows `recentErrors` | Those clicks missing from analytics until requeued | Fix cause → `POST /api/v1/admin/outbox/requeue-dead` (audited) | `AnalyticsPipelineIT.deadRowsAreParkedVisibleToAdminsAndCanBeRequeued` |
| Poison event | `redirectx_kafka_dead_lettered_total{exception}` | One event lost to analytics; partition keeps flowing | Inspect / replay from `.DLT` (runbook) | `KafkaPipelineIT.poisonMessageGoesToDeadLetterTopicAndDoesNotBlockThePartition`, `AnalyticsPipelineIT.oneBadEventDoesNotBlockTheRestOfTheBatch` |
| Duplicate delivery | `analytics_events{result=duplicate}` | None | `click_events.event_id` unique → no-op | `AnalyticsPipelineIT.duplicateEventDoesNotInflateAggregates`, `crashAfterSendBeforeMarkPublishedIsSafeToReplay`, `KafkaPipelineIT.duplicateKafkaDeliveryIsCountedOnce` |
| Late / out-of-order events | — (expected) | None; counted in the bucket of `occurred_at` | Counters are commutative | `AnalyticsPipelineIT.outOfOrderAndLateEventsLandInTheBucketOfWhenTheClickHappened` |
| Viral link, cache cold | `cache_requests{result=miss}` spike | None; one DB query per code per instance | Single-flight per code | `RedirectServiceTest.concurrentMissesOnOneCodeShareASingleDatabaseLoad` |
| Click queue full | `redirectx_clicks_dropped_total` | Redirect unaffected; those clicks not counted | Automatic once the writer catches up | `ClickCaptureBackpressureTest.fullQueueDropsAndCountsInsteadOfBlockingTheRedirect` |
| App crash | Render restart / health check | Brief outage | In-memory queue (≤ queue size) lost; outbox rows and Kafka offsets durable | `KafkaPipelineIT.consumerRestartResumesFromCommittedOffset` |
