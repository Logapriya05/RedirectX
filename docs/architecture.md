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
2. `HGET link:v1:{code} data` (200 ms timeout). Hit → use it. Miss → DB, then populate via Lua CAS with TTL ≤ time to expiry. Error → DB only.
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

## Failure modes

| Failure | Behaviour |
|---|---|
| Redis down / slow | 200 ms timeout, fallback to PostgreSQL, `cache.requests{result=error}` counts it; failed invalidations retried every 2 s |
| Kafka down | Redirects unaffected; outbox rows stay pending with backoff; drained after recovery (verified manually) |
| Duplicate delivery | `click_events.event_id` unique → no-op (`analytics.events{result=duplicate}`) |
| Poison message | Straight to `redirectx.click-events.v1.DLT` with exception headers (verified manually) |
| PostgreSQL down | Cached redirects still work; misses return 503 `storage_unavailable`; click writes retried 3× then dropped and counted |
| Click queue full | New clicks dropped and counted; redirect latency unaffected |
| App crash | In-memory clicks lost (≤ queue size); outbox rows and Kafka offsets are durable |
