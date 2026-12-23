# Failure runbook

Short, tested procedures for the four incidents the checklist names. Each one starts from what you see on the
Grafana dashboard (`docker compose --profile observability up -d`, http://localhost:3000) or in
`/actuator/prometheus`. Admin endpoints need an ADMIN token (promote a user with SQL:
`UPDATE users SET role='ADMIN' WHERE email='…'`, then log in again). The full failure matrix, with the test
behind each row, is in [architecture.md](architecture.md#failure-matrix).

Every response carries `X-Request-Id`, and every log line of that request shows `[req=… trace=…]`. When
someone reports an error, ask for that header value and grep the logs for it.

## 1. Redis outage

**You see:** "Redis circuit" panel shows Open; `redirectx_cache_requests_total{result="skipped"}` rising.

**Users see:** nothing broken. Redirects come from PostgreSQL (slower, more DB load); rate limiting is off
(fails open) while Redis is down.

**Do:**
1. Check Redis: `docker compose ps redis` (health check runs `redis-cli ping`), or the Render Key Value page.
2. Restart it if needed: `docker compose restart redis`.
3. Nothing else. The breaker sends one probe every 5 s and closes on success. Cache updates that failed during
   the outage are retried every 2 s, so no stale entry survives (`RedirectCacheIT.realRedisPause…`).
4. Watch PostgreSQL pool usage (`hikaricp_connections_active`) while the cache is cold.

## 2. Kafka outage (Kafka transport only)

**You see:** "Outbox backlog" and "Oldest pending click" climbing; delivery failures on the outbox panel;
logs `Outbox delivery failed for row …`.

**Users see:** redirects unaffected; dashboard numbers stop moving.

**Do:**
1. `docker compose --profile kafka ps kafka` (health check calls `kafka-broker-api-versions.sh`).
2. Bring it back: `docker compose --profile kafka up -d kafka`.
3. The publisher retries with exponential backoff (2 s … 5 min, ±20% jitter), so the backlog drains on its own
   within a few minutes of recovery (`KafkaPipelineIT.brokerOutageLeavesRecoverableBacklogNotLoss`).
4. If the outage lasted long enough for rows to reach 10 attempts, they are now **dead**. Go to section 3.

## 3. Outbox backlog / dead rows

**You see:** `redirectx_outbox_dead` > 0, or the backlog not draining while the transport is healthy.

**Do:**
1. See what is wrong:
   ```bash
   curl -s -H "Authorization: Bearer $ADMIN" http://localhost:8080/api/v1/admin/outbox
   # {"pending":0,"oldestPendingAgeSeconds":0,"dead":42,"recentErrors":["…"]}
   ```
2. Fix the cause shown in `recentErrors` (broker address, topic missing, DB constraint).
3. Requeue them. This gives each dead row a fresh set of attempts, starting now, and writes an
   `OUTBOX_REQUEUED` audit event:
   ```bash
   curl -s -X POST -H "Authorization: Bearer $ADMIN" http://localhost:8080/api/v1/admin/outbox/requeue-dead
   # {"requeued":42}
   ```
4. Requeueing twice is safe. Aggregation deduplicates by `event_id`, so a row that was in fact delivered is
   counted once (`AnalyticsPipelineIT.deadRowsAreParkedVisibleToAdminsAndCanBeRequeued`).

A backlog that grows under steady traffic with no errors means analytics can't keep up: raise
`app.outbox.batch-size` (default 500), or move to the Kafka transport.

## 4. Dead-letter topic: inspect and replay

**You see:** "Kafka retries and dead letters" panel shows DLT entries, by exception type.

Events land in `redirectx.click-events.v1.DLT` when they can never succeed (unparseable payload, unknown
schema version, unknown link id) or failed 3 retries. Kafka adds headers with the reason.

**Inspect** (the original record plus its `kafka_dlt-exception-message` header; the headers contain binary
values, so add `grep -a <link id or event id>` when you filter the output):
```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic redirectx.click-events.v1.DLT --from-beginning --property print.headers=true --property print.key=true \
  --timeout-ms 5000
```

**Decide:** poison payloads (bad JSON, unknown version) should stay where they are; replaying them only sends
them back to the DLT. Transient failures (the DB was down during all 3 retries) can be replayed.

**Replay** the replayable ones by copying them back to the main topic with the same key. A replayed event that
was already counted is ignored by the `event_id` unique constraint, so replay cannot double count:
```bash
docker compose exec kafka bash -c '/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic redirectx.click-events.v1.DLT --from-beginning --property print.key=true --property key.separator="|" \
  --timeout-ms 5000 | grep '"schemaVersion":1' \
  | /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 \
  --topic redirectx.click-events.v1 --property parse.key=true --property key.separator="|"'
```
The `grep` keeps only well-formed v1 events; narrow it further (a link id, a time) to replay less. This procedure was run end to end on 2026-12-23 against a real Kafka 3.9.1 broker: a click sent while
PostgreSQL was stopped went to the DLT after its retries; one replay counted it, a second replay did not count it
again. `KafkaPipelineIT.dbOutageDeadLettersOnlyTheFailingEventAndReplayCountsItOnce` repeats this in CI.
There is no replay endpoint on purpose: replay is a rare,
deliberate operator action, and the console tools show exactly what is being sent.

## 5. PostgreSQL unreachable

**You see:** 503 `storage_unavailable` responses, Hikari timeout errors in the logs.

**Users see:** links already in Redis keep redirecting. Uncached links, sign-in and the dashboard return 503
within about 4 s; nothing hangs (`DatabaseOutageIT`).

**Do:** restore the database (Neon status page in production, `docker compose up -d postgres` locally). The app
needs no restart: broken connections are evicted and replaced on the next request. Clicks captured during the
outage were retried 3 times and then dropped (`redirectx_clicks_dropped_total`). That loss is accepted and
documented in [known-limitations.md](known-limitations.md).
