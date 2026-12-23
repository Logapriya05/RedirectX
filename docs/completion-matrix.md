# Completion matrix

RedirectX checked item by item against `02_RedirectX_Claude_Implementation_Checklist.md` (2026-12-22).
The checklist's rule applies: an item is **DONE** only with a passing test or a document as evidence.
**N/A** items give the reason. Test names are `Class.method` under `src/test/java`.

The checklist has 211 checkboxes; closely related ones share a row here. Every row is DONE except three N/A rows
(each with its reason) and the last row of section 17, which is the owner's own.
Gaps found by this audit and closed in the same change are marked *(new)*.

## 1. Product and user journeys
| Item | Status | Evidence |
|---|---|---|
| Guest resolves an active link | DONE | `RedirectCacheIT.redirectPopulatesCacheAndDisableTakesEffectImmediately`, smoke test |
| User creates, lists, inspects, edits, disables, deletes owned links | DONE | `OwnershipIT.*`, `LinkCreationIT.*`, `AbuseProtectionIT.quotaCountsNonDeletedLinksAndFreesUpOnDelete` |
| Admin inspects reports, applies moderation | DONE | `AbuseProtectionIT.abuseReportModerationFlow` |
| Creation validates destination, alias, expiry, quota | DONE | `UrlPolicyTest.*`, `AbuseProtectionIT.concurrentCreatesCannotExceedQuota` |
| Redirect checks status and expiry | DONE | `RedirectServiceTest.decidesByStatusAndExpiry`, `RedirectCacheIT.cachedLinkStopsRedirectingAtExpiry` |
| Analytics async, does not gate the redirect | DONE | ADR-005; `ClickCaptureBackpressureTest` *(new)* |
| Dashboard reads aggregates | DONE | `AnalyticsService` javadoc; `AnalyticsPipelineIT.redirectToClickToOutboxToAggregateToDashboard` |
| Deletion semantics defined | DONE | Soft delete (`status=DELETED`, 404, tombstone in cache): ADR-009, ADR-003, docs/architecture.md "Edit / disable / delete" |
| Link expiry and cache-expiry semantics | DONE | ADR-004, ADR-009: TTL = min(1 h, time to `expires_at`), expiry re-checked on every hit |

## 2. Architecture and boundaries
| Item | Status | Evidence |
|---|---|---|
| Modular Spring Boot app; worker may be separate | DONE | One process, packages `auth link redirect analytics abuse common` (docs/architecture.md). Kafka consumer runs in-process (ADR-007) |
| Identity / link / short-code / redirect / cache / outbox / Kafka / analytics / abuse modules | DONE | Package map in docs/architecture.md "Components" |
| Controllers hold no business logic | DONE | Controllers delegate to `*Service`; validation via DTO annotations |
| PostgreSQL authoritative; Redis cache only; Kafka distribution only | DONE | ADR-004, ADR-006, ADR-007; `DatabaseOutageIT` *(new)*, `RedirectCacheIT.redisOutageFallsBackToPostgres` |
| Redirect path isolated from analytics | DONE | Bounded queue + writer thread; `ClickCaptureBackpressureTest` *(new)* |

## 3. Identity and authorization
| Item | Status | Evidence |
|---|---|---|
| Registration/login, BCrypt | DONE | ADR-008; `OwnershipIT.validationErrorsUseProblemDetails` |
| JWT lifecycle documented | DONE | ADR-008, README `JWT_TTL` (2 h, no refresh: known-limitations) |
| Owner-only management and analytics; never trust client owner id; no IDOR | DONE | `OwnershipIT.ownerBCannotReadOrModifyOwnerALinksOrAnalytics` (read, update, disable, delete, 4 analytics endpoints) |
| Admin-only moderation and operational endpoints | DONE | `AbuseProtectionIT.abuseReportModerationFlow`, `AnalyticsPipelineIT.deadRowsAreParkedVisibleToAdminsAndCanBeRequeued` *(new)* (403 for non-admin) |
| Rate limits (auth, create, reports, redirects) | DONE | `AbuseProtectionIT.authEndpointsAreRateLimitedPerIp`, `linkCreationIsRateLimitedPerUser`, `redirectsAreRateLimitedPerIp…` |
| Per-user quotas | DONE | `AbuseProtectionIT.concurrentCreatesCannotExceedQuota` |
| Secrets outside repo | DONE | `.env.example`, `render.yaml` uses `sync: false`; no secrets committed |
| CORS for known origin | DONE | `SecurityConfig` + `APP_CORS_ORIGINS` (README) |
| Security tests A vs B | DONE | `OwnershipIT` (4 tests) |

## 4. Short-code generation
| Item | Status | Evidence |
|---|---|---|
| DB id + Base62 | N/A | The other option was chosen: ids would be guessable and leak volume (ADR-002) |
| SecureRandom Base62 with retry | DONE | `SecureRandomShortCodeGeneratorTest`, ADR-002 |
| Alphabet, length, entropy, predictability trade-off | DONE | ADR-002: 62⁷ ≈ 3.5 × 10¹², ~41.7 bits |
| Unique constraint; aliases share it | DONE | V1 `uq_links_short_code`; `LinkCreationIT.customAliasCannotCollideWithGeneratedCode` |
| Reserved aliases | DONE | `UrlPolicyTest.aliasRules` |
| Bounded retry; forced collision; exhaustion | DONE | `LinkCreationIT.collisionIsRetriedWithANewCandidate`, `retriesAreBoundedAndFailCleanly` |
| Concurrent alias creation | DONE | `LinkCreationIT.concurrentCustomAliasCreationYieldsExactlyOneWinner` |
| Base62 round trip | DONE | `Base62Test.roundTripsKnownAndRandomValues` |
| No "collision impossible" claim | DONE | ADR-002 states the probability and the retry |

## 5. Link management and URL safety
| Item | Status | Evidence |
|---|---|---|
| http/https only; reject `javascript:`, `data:`, malformed | DONE | `UrlPolicyTest.rejectsUnsafeOrInvalid` |
| Validate without changing semantics | DONE | `UrlPolicy` keeps the URL as given (trim only) |
| Alias validation, expiry validation, state behavior | DONE | `UrlPolicyTest.aliasRules`, ADR-003 |
| Update policy; disable invalidates cache | DONE | `RedirectCacheIT.editInvalidatesCachedDestination`, `redirectPopulatesCacheAndDisableTakesEffectImmediately` |
| Delete documented | DONE | ADR-003 |
| Paginated list with filter and sort | DONE | `OwnershipIT.listSupportsStatusFilterAndPagination` |
| Abuse report workflow | DONE | API + public form *(new)* (docs/screenshots/report-link.png) + moderation page |
| Allowed-domain / blocklist | N/A | Optional "if justified": no data source for a meaningful list on a free tier; listed in known-limitations |
| Not an open phishing service; acceptable use documented | DONE | README "Abuse handling and admins" *(acceptable-use text new)* |

## 6. Redirect engine
| Item | Status | Evidence |
|---|---|---|
| `/r/{code}`, format check first | DONE | `RedirectServiceTest.malformedCodeNeverTouchesCacheOrDb` |
| Redis first, PostgreSQL on miss, verify state and expiry | DONE | `RedirectCacheIT.*` |
| Cache value has destination, state, version, expiry | DONE | `CachedLink` record; ADR-004 |
| TTL never outlives expiry; disabled never cached as active | DONE | `RedirectCacheIT.cachedLinkStopsRedirectingAtExpiry`, `staleReaderCannotResurrectDisabledLink` |
| 302 vs 301 explained | DONE | ADR-003 |
| Missing → 404; disabled/expired never redirect | DONE | `RedirectCacheIT.missingAndMalformedCodes`, smoke test |
| Does not wait for Kafka | DONE | ADR-005; `ClickCaptureBackpressureTest` |
| Redis unavailable defined | DONE | ADR-013, `RedirectCacheIT.withRedisDownRedirectsStopWaitingOnceTheSharedBreakerOpens` |
| Bounded DB timeout | DONE *(fixed)* | Socket timeout added after `DatabaseOutageIT` exposed a hang (ADR-016) |
| Stale cache cannot resurrect | DONE | `RedirectCacheIT.staleReaderCannotResurrectDisabledLink` (Lua version CAS) |
| Tests: hit, miss, expiry, invalidation, Redis outage, DB outage | DONE | `RedirectCacheIT` (8), `DatabaseOutageIT` *(new)* |

## 7. Redis design
| Item | Status | Evidence |
|---|---|---|
| Key format and schema version | DONE | `link:v1:{code}` (ADR-004) |
| Cached fields, serialization compatibility | DONE | ADR-004; the `v1` in the key changes on incompatible change |
| TTL policy documented and tested | DONE | ADR-004; `RedirectCacheIT.cachedLinkStopsRedirectingAtExpiry` |
| Cache-aside; invalidation on update/disable/delete | DONE | `RedirectCacheIT.*` |
| Concurrent misses / stampede | DONE *(new)* | `RedirectServiceTest.concurrentMissesOnOneCodeShareASingleDatabaseLoad`, ADR-016 |
| Hot keys, bounded memory | DONE | `maxmemory 128mb allkeys-lru` (compose); TTL ≤ 1 h; hot keys served by one Redis, see known-limitations |
| Redis outage falls back; not needed for correctness | DONE | `RedirectCacheIT.redisOutageFallsBackToPostgres`, `realRedisPauseFallsBack…` |
| Hit ratio and latency warm/cold measured and published | DONE | docs/performance.md (k6, environment, method) |

## 8. Click analytics and privacy
| Item | Status | Evidence |
|---|---|---|
| Event schema and version | DONE | `ClickEvent` (schemaVersion 1); `ClickEventCodecTest` |
| Minimal fields; referrer domain; coarse device | DONE | `RequestClassifierTest.*` |
| Totals and time series | DONE | `AnalyticsPipelineIT.redirectToClickToOutboxToAggregateToDashboard` |
| Unique visitor policy (daily HMAC), no raw IP | DONE | ADR-010; `RequestClassifierTest.visitorKeyIsStableWithinADayAndRotatesDaily` |
| Retention | DONE | 90 days raw; `AbuseProtectionIT.retentionDeletesOldRawClicksButKeepsAggregates` |
| No precise location | DONE | No geo lookup anywhere (ADR-010) |
| Sanitize UA/referrer | DONE *(guard new)* | Raw UA never stored (category only); referrer reduced to host: `RequestClassifierTest.referrerKeepsOnlyASafeHostAndDropsPathQueryAndJunk` |
| Daily/hourly aggregates, dashboard uses them | DONE | V2 tables; `AnalyticsPipelineIT.batchAggregationMatchesPerEventCounts` |
| Duplicate and out-of-order tests | DONE | `AnalyticsPipelineIT.duplicateEventDoesNotInflateAggregates`, `outOfOrderAndLateEventsLandInTheBucketOfWhenTheClickHappened` *(new)* |
| Unique-visitor approximation documented | DONE | known-limitations, UI tile label "daily, summed" |

## 9. Transactional outbox
| Item | Status | Evidence |
|---|---|---|
| Dual-write problem documented | DONE | ADR-006 |
| Business record + outbox in one transaction | N/A | A click has no separate business row: the outbox row *is* the durable click. Link changes don't emit events (cache sync is post-commit, ADR-004) |
| Row fields incl. attempts | DONE | V2 `outbox_events` (ER diagram in docs/architecture.md) |
| Safe under concurrent publishers | DONE | `FOR UPDATE SKIP LOCKED` (`OutboxPublisher`) |
| Wait for broker ack, mark after ack | DONE | `KafkaClickEventTransport` waits on each future; `AnalyticsPipelineIT.crashAfterSendBeforeMarkPublishedIsSafeToReplay` |
| Bounded backoff | DONE | `ClickEventCodecTest.outboxBackoffIsExponentialAndCapped` (+ jitter *(new)*) |
| No permanently stuck rows | DONE *(new)* | Dead rows visible and requeueable: `AnalyticsPipelineIT.deadRowsAreParkedVisibleToAdminsAndCanBeRequeued`, runbook §3 |
| Backlog count and oldest age monitored | DONE | `redirectx_outbox_backlog`, `…oldest_pending_age_seconds` (dashboard) |
| Sync persistence trade-off documented | DONE | ADR-005 (async queue, loss window in known-limitations) |
| No exactly-once claim | DONE | ADR-006 "at-least-once + idempotent consumer" |

## 10. Kafka event processing
| Item | Status | Evidence |
|---|---|---|
| Topics, partitions, key, group documented | DONE | docs/architecture.md, ADR-006 (key = link id) |
| Schema versioned and validated | DONE | `ClickEventCodec` rejects unknown version; `ClickEventCodecTest` |
| Dedup by event id; unique constraint | DONE | `click_events.event_id UNIQUE`; `KafkaPipelineIT.duplicateKafkaDeliveryIsCountedOnce` |
| Atomic / idempotent aggregate update | DONE | Savepoint batch (ADR-011); `AnalyticsPipelineIT.oneBadEventDoesNotBlockTheRestOfTheBatch` |
| Transient vs poison retry; DLT | DONE | `KafkaPipelineIT.poisonMessageGoesToDeadLetterTopicAndDoesNotBlockThePartition` |
| DLQ inspection and replay documented | DONE *(new)* | docs/runbook.md §4; run by hand on Kafka 3.9.1 and in CI: `KafkaPipelineIT.dbOutageDeadLettersOnlyTheFailingEventAndReplayCountsItOnce` |
| Duplicate, delayed, malformed, out-of-order | DONE | Tests above + `outOfOrderAndLateEvents…` *(new)* |
| Lag, throughput, retries, DLQ count monitored | DONE *(new)* | `redirectx.kafka.retries`, `redirectx.kafka.dead_lettered`, client lag gauge, asserted in `KafkaPipelineIT.poison…`; 3 dashboard panels |
| Outage → recoverable backlog | DONE | `KafkaPipelineIT.brokerOutageLeavesRecoverableBacklogNotLoss` |
| At-least-once explained; no exactly-once claim | DONE | ADR-006 |

## 11. Analytics APIs and dashboard
| Item | Status | Evidence |
|---|---|---|
| Summary, time series (bounded range/interval), referrers, devices | DONE | `AnalyticsController`; range limit in `AnalyticsService` |
| Pagination | DONE | Links list, admin report list |
| Create/manage UI, copy button, status/expiry display | DONE | `LinksPage.tsx`; docs/screenshots/links.png |
| Charts and date filters | DONE | `AnalyticsPage.tsx` range selector; analytics.png |
| Abuse report flow | DONE *(new)* | `ReportForm.tsx`; report-link.png |
| Typed API client | DONE | `frontend/src/api.ts` |
| Loading, empty, error, unauthorized, stale states | DONE *(stale new)* | Loading/error/empty in each page; 401 → sign-out (`setUnauthorizedHandler`); "Updated … · N clicks still being processed" (`AnalyticsPipelineIT.summaryTellsTheDashboardHowManyClicksAreStillInFlight`) |
| Backend enforces auth | DONE | `OwnershipIT` |
| Accessible forms | DONE | Labels wrap every input, `role="alert"` errors |
| No fake analytics | DONE | All numbers come from the API; empty states say "No … data yet" |

## 12. Database and API quality
| Item | Status | Evidence |
|---|---|---|
| Flyway + `ddl-auto=validate` | DONE | application.yml; every IT boots against migrations |
| Unique code, unique event id, FKs, indexes | DONE | V1–V4; ER diagram |
| Transaction boundaries | DONE | docs/architecture.md "Transaction boundaries" |
| DTO validation, Problem Details, status codes | DONE | `OwnershipIT.validationErrorsUseProblemDetails` |
| OpenAPI/Swagger | DONE *(new)* | `ApiContractIT.openApiSpecDescribesThePublicContract`; docs/openapi.json |
| API versioning | DONE | `/api/v1`, topic `.v1`, cache key `v1` |
| No entity leakage / stack traces | DONE | DTO records only; `GlobalExceptionHandler` |
| Pagination limits | DONE | `LinkService.MAX_PAGE_SIZE` |
| Audit events | DONE | `LINK_CREATED/UPDATED/DISABLED/DELETED`, admin actions, `OUTBOX_REQUEUED` *(new)* |

## 13. Reliability patterns
| Item | Status | Evidence |
|---|---|---|
| Timeouts DB, Redis, Kafka | DONE *(DB socket timeout new)* | application.yml; `DatabaseOutageIT` |
| Retry only transient, bounded | DONE | Kafka not-retryable list; outbox max attempts |
| Backoff and jitter | DONE *(jitter new)* | `ClickEventCodecTest.outboxBackoffIsExponentialAndCapped` |
| Circuit breaker only on a real dependency | DONE | Redis only (ADR-013) |
| Bulkhead | DONE | Bounded capture queue + dedicated writer thread; `ClickCaptureBackpressureTest` *(new)* |
| Rate limits and quotas | DONE | Section 3 |
| Graceful analytics degradation | DONE | Failure matrix |
| Stampede / hot key | DONE *(new)* | Section 7 |
| DLQ and replay | DONE | runbook §4 |
| Failure matrix with detection, impact, recovery, test | DONE *(new)* | docs/architecture.md "Failure matrix" |

## 14. Testing
| Item | Status | Evidence |
|---|---|---|
| Code generation and URL unit tests | DONE | `Base62Test`, `SecureRandomShortCodeGeneratorTest`, `UrlPolicyTest` |
| Collision and concurrent alias | DONE | `LinkCreationIT` |
| Expiry / disable | DONE | `RedirectCacheIT` |
| Redis hit/miss/invalidation/outage | DONE | `RedirectCacheIT` |
| Owner authorization | DONE | `OwnershipIT` |
| Outbox transaction rollback | DONE | `AnalyticsPipelineIT.failedDeliveryStaysPendingWithBackoff` (publisher tx), `oneBadEventDoesNotBlockTheRestOfTheBatch` (savepoint rollback) |
| Publisher crash / retry | DONE | `AnalyticsPipelineIT.crashAfterSendBeforeMarkPublishedIsSafeToReplay` |
| Duplicate consumer | DONE | `KafkaPipelineIT.duplicateKafkaDeliveryIsCountedOnce` |
| Kafka unavailable / lag / DLQ | DONE | `KafkaPipelineIT.brokerOutage…`, `poison…` (incl. lag gauge and DLT counter *(new)*) |
| Aggregate correctness | DONE | `AnalyticsPipelineIT.batchAggregationMatchesPerEventCounts` |
| Testcontainers PG, Redis, Kafka | DONE | `IntegrationTestBase`, `KafkaPipelineIT` |
| API integration tests | DONE | MockMvc ITs; `ApiContractIT` *(new)* |
| k6 warm and cold | DONE | loadtest/redirect.js; docs/performance.md |
| Reproducible command and environment | DONE | README "Tests", performance.md |
| CI runs build and tests, no silent skips | DONE | .github/workflows/ci.yml (`./mvnw verify`, frontend build, Docker image) |

## 15. Observability, load testing, deployment
| Item | Status | Evidence |
|---|---|---|
| Health/readiness | DONE | `management.endpoint.health.probes` |
| Structured logs with correlation ids | DONE *(new)* | `LOG_FORMAT=ecs` JSON; `X-Request-Id` + trace id on each line: `RequestIdFilterTest`, `ApiContractIT.everyResponseCarriesARequestIdForLogCorrelation` |
| RPS, p50/95/99, errors, hit ratio, DB latency, backlog, lag, throughput, DLQ | DONE *(DB, lag, DLQ panels new)* | 18-panel Grafana dashboard (observability/generate-dashboard.py); metric names checked against `/actuator/prometheus` |
| OTel tracing | DONE | `TracingIT` (HTTP → Redis → SQL in one trace). Outbox→consumer is a separate trace by design: the scheduled publisher is not traced (ADR-015) |
| Prometheus/Grafana | DONE | compose profile `observability` |
| k6 dataset, concurrency, duration, warm-up, command | DONE | docs/performance.md |
| Measured numbers only | DONE | performance.md, deployment.md |
| Dockerfile; Compose health checks | DONE *(redis, kafka checks new)* | Dockerfile, docker-compose.yml |
| `.env.example`, no secrets | DONE | `.env.example` |
| GitHub Actions | DONE | ci.yml |
| Deployment and migration instructions | DONE | docs/deployment.md (Flyway runs at start) |
| Failure runbook | DONE *(new)* | docs/runbook.md |

## 16. Repository and interview evidence
| Item | Status | Evidence |
|---|---|---|
| README, architecture, redirect sequence, event flow | DONE *(sequence and flow new)* | README; docs/architecture.md "Diagrams" |
| ER diagram matching migrations | DONE *(new)* | docs/architecture.md (from V1–V4) |
| API docs | DONE | docs/api-examples.md, docs/openapi.json |
| DECISIONS covers code gen, redirect status, Redis, partition key, outbox, privacy | DONE | ADR-002, 003, 004, 006 (partition key = link id), 010 |
| Benchmarks honest and reproducible | DONE | performance.md |
| Screenshots of the real app | DONE | docs/screenshots/ (5 + report form) |
| Explanations of the concepts | DONE | DECISIONS.md + the separate interview guide |

## 17. Release gate
| Item | Status | Evidence |
|---|---|---|
| End-to-end create, ownership, expiry, redirect | DONE | Smoke test 13/13 (local and live) |
| Concurrent collision safe | DONE | `LinkCreationIT` |
| Disabled/expired never redirect | DONE | `RedirectCacheIT` |
| Redis outage not permanent | DONE | `RedirectCacheIT` |
| Analytics doesn't block redirects | DONE | `ClickCaptureBackpressureTest` |
| Outbox/Kafka recovers | DONE | `KafkaPipelineIT.brokerOutage…`, `deadRowsAreParked…` |
| Duplicates don't inflate | DONE | Section 10 |
| Owner isolation tests pass | DONE | `OwnershipIT` |
| Load tests and metrics reproducible | DONE | performance.md, observability.md |
| Clean clone setup, migrations, CI, docs, demo | DONE | Fresh clone: `./mvnw verify` and `npm ci && npm run build` (DAILY_LOG 2026-12-22); CI green; live demo |
| No critical/high security or data-integrity defect | DONE | None known after this audit; the one found (DB hang) is fixed. No external security audit was done |
| You can explain the trade-offs yourself | OWNER | Logapriya's part; the interview guide is the prep material |
