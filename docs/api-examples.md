# API examples

Responses below were captured from a local run (token shortened). All errors use RFC 7807
Problem Details with an extra stable `code` field. Dates are UTC.

```bash
BASE=http://localhost:8080
```

## Auth

```bash
curl -s -X POST $BASE/api/v1/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"demo@example.com","password":"password123"}'
```
```json
{"accessToken":"eyJhbGciOiJIUzI1NiJ9...","tokenType":"Bearer","expiresAt":"2026-12-21T20:52:37.630370529Z","user":{"id":3,"email":"demo@example.com"}}
```
`POST /api/v1/auth/login` takes the same body and returns the same shape. Wrong password → `401 invalid_credentials`.

```bash
TOKEN=...   # accessToken from above
AUTH="Authorization: Bearer $TOKEN"
```

## Links

Create (alias and expiry optional; omit `customAlias` for a random 7-character code):
```bash
curl -s -X POST $BASE/api/v1/links -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"destinationUrl":"https://spring.io/guides","customAlias":"spring-guides","expiresAt":"2027-06-30T00:00:00Z"}'
```
```json
{"id":8,"shortCode":"spring-guides","shortUrl":"http://localhost:8080/r/spring-guides","destinationUrl":"https://spring.io/guides","customAlias":true,"status":"ACTIVE","effectiveStatus":"ACTIVE","expiresAt":"2027-06-30T00:00:00Z","createdAt":"2026-12-21T18:52:37.717414Z","updatedAt":"2026-12-21T18:52:37.717414Z"}
```

List (`status` = ACTIVE | EXPIRED | DISABLED; `sort` = createdAt,desc | createdAt,asc | expiresAt,asc | expiresAt,desc; `size` ≤ 100):
```bash
curl -s "$BASE/api/v1/links?page=0&size=2&status=ACTIVE&sort=createdAt,desc" -H "$AUTH"
```
```json
{"items":[{"id":8,"shortCode":"spring-guides", "...": "..."}],"page":0,"size":2,"totalItems":1,"totalPages":1}
```

Get / update / disable / delete:
```bash
curl -s $BASE/api/v1/links/8 -H "$AUTH"
curl -s -X PATCH $BASE/api/v1/links/8 -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"destinationUrl":"https://spring.io/guides/gs/rest-service"}'      # or {"expiresAt":"..."} / {"clearExpiry":true}
curl -s -X POST $BASE/api/v1/links/8/disable -H "$AUTH"                  # -> link with "status":"DISABLED"
curl -s -X DELETE $BASE/api/v1/links/8 -H "$AUTH" -w '%{http_code}\n'    # -> 204 (soft delete)
```

## Redirect

```bash
curl -si $BASE/r/spring-guides
```
```
HTTP/1.1 302
Location: https://spring.io/guides/gs/rest-service
Cache-Control: no-store
```

| Case | Status | `code` |
|---|---|---|
| Active | 302 | — |
| Disabled | 410 | `link_disabled` |
| Expired | 410 | `link_expired` |
| Unknown or deleted | 404 | `link_not_found` |
| Malformed (not `[A-Za-z0-9_-]{1,32}`) | 400 | `malformed_code` |

## Analytics (owner only; `from`/`to` are inclusive ISO dates, default last 30 days)

```bash
curl -s "$BASE/api/v1/links/8/analytics/summary?from=2026-12-01&to=2026-12-21" -H "$AUTH"
{"linkId":8,"from":"2026-12-01","to":"2026-12-21","totalClicks":1,"uniqueVisitors":1}

curl -s "$BASE/api/v1/links/8/analytics/timeseries?from=2026-12-19&to=2026-12-21&interval=day" -H "$AUTH"
{"linkId":8,"interval":"day","points":[{"bucketStart":"2026-12-19T00:00:00Z","clicks":0},{"bucketStart":"2026-12-20T00:00:00Z","clicks":0},{"bucketStart":"2026-12-21T00:00:00Z","clicks":1}]}
# interval=hour allows at most 7 days

curl -s "$BASE/api/v1/links/4/analytics/referrers" -H "$AUTH"    # a link with more traffic; top 10
[{"referrer":"(direct)","clicks":8},{"referrer":"t.co","clicks":7},{"referrer":"news.ycombinator.com","clicks":4}]

curl -s "$BASE/api/v1/links/8/analytics/devices" -H "$AUTH"
{"mobile":0,"desktop":1,"tablet":0,"bot":0,"other":0}

curl -s "$BASE/api/v1/analytics/top-links?limit=3" -H "$AUTH"
[{"linkId":8,"shortCode":"spring-guides","destinationUrl":"https://spring.io/guides/gs/rest-service","clicks":1}]
```

## Error examples

```json
// POST /api/v1/links with an alias that exists -> 409
{"type":"https://redirectx.dev/problems/alias_taken","title":"Conflict","status":409,"detail":"This alias is already in use","instance":"/api/v1/links","code":"alias_taken"}

// reserved alias -> 400
{"type":"https://redirectx.dev/problems/reserved_alias","title":"Bad Request","status":400,"detail":"This alias is reserved","instance":"/api/v1/links","code":"reserved_alias"}

// destinationUrl "javascript:alert(1)" -> 400
{"type":"https://redirectx.dev/problems/unsafe_url","title":"Bad Request","status":400,"detail":"Only http and https destinations are allowed","instance":"/api/v1/links","code":"unsafe_url"}

// invalid body -> 400 with per-field errors
{"type":"https://redirectx.dev/problems/validation_failed","title":"Bad Request","status":400,"detail":"Request validation failed","instance":"/api/v1/auth/register","code":"validation_failed","errors":{"email":"must be a well-formed email address","password":"must be 8-72 characters"}}

// another user's link, or a missing one -> 404 (same response, so ids cannot be probed)
{"type":"https://redirectx.dev/problems/not_found","title":"Not Found","status":404,"detail":"Link not found","instance":"/api/v1/links/999","code":"not_found"}

// no / invalid token -> 401
{"type":"https://redirectx.dev/problems/unauthorized","title":"Unauthorized","status":401,"detail":"Missing or invalid access token","code":"unauthorized"}
```

## Abuse reports and moderation

```bash
# Anyone (token optional)
curl -s -X POST $BASE/api/v1/abuse-reports -H 'Content-Type: application/json' \
  -d '{"shortCode":"verify-acct","reason":"PHISHING","details":"Pretends to be a bank login page"}'
{"id":1,"status":"OPEN"}                                              # 202 Accepted

# Admin only (403 for normal users)
curl -s "$BASE/api/v1/admin/abuse-reports?status=OPEN" -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s -X POST $BASE/api/v1/admin/abuse-reports/1/resolve -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' -d '{"action":"DISABLE_LINK"}'    # or {"action":"DISMISS"}
```

## Limits

```json
// Too many requests -> 429, with a Retry-After header (seconds)
{"type":"https://redirectx.dev/problems/rate_limited","title":"Too Many Requests","status":429,"detail":"Too many requests, retry after 60 s","code":"rate_limited"}

// Link quota reached -> 403
{"type":"https://redirectx.dev/problems/quota_exceeded","title":"Forbidden","status":403,"detail":"Link quota reached (1000). Delete unused links to create new ones.","code":"quota_exceeded"}
```
