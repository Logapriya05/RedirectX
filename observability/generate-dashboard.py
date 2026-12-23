# Regenerates grafana/dashboards/redirectx.json (run from the repo root: python3 observability/generate-dashboard.py).
import json
DS={"type":"prometheus","uid":"prometheus"}
panels=[]; pid=[0]
def nid():
    pid[0]+=1; return pid[0]
def stat(title, expr, x, unit, desc, decimals=None, mappings=None, thresholds=None, w=5):
    p={"type":"stat","title":title,"description":desc,"datasource":DS,"gridPos":{"x":x,"y":0,"w":w,"h":4},"id":nid(),
       "targets":[{"refId":"A","expr":expr,"datasource":DS}],
       "options":{"reduceOptions":{"calcs":["lastNotNull"]},"colorMode":"value","graphMode":"none","textMode":"value"},
       "fieldConfig":{"defaults":{"unit":unit,"color":{"mode":"fixed","fixedColor":"text"}},"overrides":[]}}
    if decimals is not None: p["fieldConfig"]["defaults"]["decimals"]=decimals
    if mappings: p["fieldConfig"]["defaults"]["mappings"]=mappings
    if thresholds:
        p["fieldConfig"]["defaults"]["thresholds"]=thresholds
        p["fieldConfig"]["defaults"]["color"]={"mode":"thresholds"}
    panels.append(p)
def ts(title, targets, x, y, unit, desc, w=12, h=8, stack=False):
    panels.append({"type":"timeseries","title":title,"description":desc,"datasource":DS,"gridPos":{"x":x,"y":y,"w":w,"h":h},"id":nid(),
       "targets":[{"refId":chr(65+i),"expr":e,"legendFormat":l,"datasource":DS} for i,(e,l) in enumerate(targets)],
       "options":{"legend":{"displayMode":"list","placement":"bottom"},"tooltip":{"mode":"multi","sort":"desc"}},
       "fieldConfig":{"defaults":{"unit":unit,"color":{"mode":"palette-classic"},
          "custom":{"lineWidth":2,"fillOpacity":0,"showPoints":"never","stacking":{"mode":"normal" if stack else "none"}}},"overrides":[]}})
R='redirectx_redirect_seconds'
stat("Redirects / s", f'sum(rate({R}_count[1m]))', 0, "reqps", "All redirect outcomes, 1-minute rate.", decimals=1)
stat("Redirect p95", f'histogram_quantile(0.95, sum by (le) (rate({R}_bucket[5m])))', 5, "s", "95th percentile redirect handling time inside the app (excludes network).", decimals=3)
stat("Cache hit ratio", 'sum(rate(redirectx_cache_requests_total{result="hit"}[5m])) / sum(rate(redirectx_cache_requests_total[5m]))', 10, "percentunit", "Share of cache lookups answered by Redis.", decimals=1)
stat("Outbox backlog", 'redirectx_outbox_backlog', 15, "short", "Click events written to the outbox but not yet delivered to analytics.", decimals=0)
stat("Redis circuit", 'max(redirectx_cache_circuit_open)', 20, "none", "Shared breaker for cache + rate limiter (ADR-013). Open = Redis is being skipped.", w=4,
     mappings=[{"type":"value","options":{"0":{"text":"✓ Closed","color":"green","index":0},"1":{"text":"⚠ Open","color":"red","index":1}}}],
     thresholds={"mode":"absolute","steps":[{"color":"green","value":None},{"color":"red","value":1}]})
ts("Redirect latency (in app)", [(f'histogram_quantile(0.50, sum by (le) (rate({R}_bucket[1m])))',"p50"),
     (f'histogram_quantile(0.95, sum by (le) (rate({R}_bucket[1m])))',"p95"),
     (f'histogram_quantile(0.99, sum by (le) (rate({R}_bucket[1m])))',"p99")], 0, 4, "s",
   "From the redirectx.redirect timer histogram. Excludes network and Tomcat queueing.")
ts("Redirects by outcome", [(f'sum by (outcome) (rate({R}_count[1m]))',"{{outcome}}")], 12, 4, "reqps",
   "redirect = 302; not_found / malformed = 404 / 400; gone_disabled / gone_expired = 410; rate_limited = 429.")
ts("Cache lookups by result", [('sum by (result) (rate(redirectx_cache_requests_total[1m]))',"{{result}}")], 0, 12, "reqps",
   "hit / miss go to Redis; error = Redis failed; skipped = circuit open, went straight to PostgreSQL.")
ts("Outbox backlog", [('redirectx_outbox_backlog',"pending events")], 12, 12, "short",
   "Should return to 0 shortly after traffic stops. Growth under steady load means analytics can't keep up.", w=6)
ts("Oldest pending click", [('redirectx_outbox_oldest_pending_age_seconds',"age")], 18, 12, "s",
   "How stale the dashboard's analytics are right now.", w=6)
ts("Analytics events", [('sum by (result) (rate(redirectx_analytics_events_total[1m]))',"{{result}}"),
     ('rate(redirectx_clicks_dropped_total[1m])',"dropped (capture queue full)")], 0, 20, "ops",
   "applied = counted; duplicate = redelivery ignored by event_id; dropped = capture queue was full.", w=8)
ts("Rate-limited requests (429)", [('sum by (bucket) (rate(redirectx_ratelimit_rejected_total[1m]))',"{{bucket}}")], 8, 20, "reqps",
   "Requests rejected by the per-IP / per-user limits.", w=8)
ts("JVM heap used", [('sum(jvm_memory_used_bytes{area="heap"})',"used"),('sum(jvm_memory_max_bytes{area="heap"})',"max")], 16, 20, "bytes",
   "Heap after GC churn; compare with the 512 MB free-plan limit.", w=8)
ts("Outbox: dead rows and delivery failures", [('redirectx_outbox_dead',"dead (gave up, needs requeue)"),
     ('rate(redirectx_outbox_publish_failures_total[1m])',"delivery failures / s")], 0, 28, "short",
   "Dead rows stop retrying after max-attempts. Fix the cause, then POST /api/v1/admin/outbox/requeue-dead (docs/runbook.md).", w=8)
ts("Kafka consumer lag", [('max by (topic) (kafka_consumer_fetch_manager_records_lag_max{topic!=\"\"})',"{{topic}}")], 8, 28, "short",
   "Kafka transport only. Records the analytics consumer is behind. Empty in local transport mode.", w=8)
ts("Kafka retries and dead letters", [('rate(redirectx_kafka_retries_total[1m])',"retries"),
     ('sum by (exception) (rate(redirectx_kafka_dead_lettered_total[1m]))',"DLT: {{exception}}")], 16, 28, "ops",
   "Retries = transient failures retried with backoff. DLT = sent to redirectx.click-events.v1.DLT (docs/runbook.md).", w=8)
ts("PostgreSQL: query time and pool", [('sum(rate(spring_data_repository_invocations_seconds_sum[1m])) / sum(rate(spring_data_repository_invocations_seconds_count[1m]))',"avg repository call"),
     ('max(hikaricp_connections_acquire_seconds_max)',"max wait for a pooled connection")], 0, 36, "s",
   "Average Spring Data repository call time (link lookups, writes) and the worst connection wait. Rising wait = pool too small or DB slow.", w=12)
ts("PostgreSQL pool connections", [('max(hikaricp_connections_active)',"active"),('max(hikaricp_connections_pending)',"waiting threads"),
     ('max(hikaricp_connections_max)',"max")], 12, 36, "short", "Hikari pool usage. Waiting threads > 0 means requests queue for a connection.", w=12)
dash={"title":"RedirectX","uid":"redirectx","schemaVersion":39,"version":1,"editable":True,"refresh":"5s",
      "time":{"from":"now-15m","to":"now"},"tags":["redirectx"],"panels":panels,
      "links":[{"title":"Traces (Jaeger)","url":"http://localhost:16686/search?service=redirectx","type":"link","targetBlank":True}]}
json.dump(dash, open('observability/grafana/dashboards/redirectx.json','w'), indent=2, ensure_ascii=False)
print(len(panels),"panels")
