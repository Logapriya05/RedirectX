#!/usr/bin/env bash
# End-to-end acceptance smoke test against a running backend (default http://localhost:8080).
# Needs: bash, curl. Works in Git Bash on Windows.
# Usage: scripts/smoke-test.sh [base-url]
set -u
BASE=${1:-http://localhost:8080}
PASS=0; FAIL=0
ok()   { echo "  PASS  $1"; PASS=$((PASS+1)); }
bad()  { echo "  FAIL  $1"; FAIL=$((FAIL+1)); }
check(){ if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (expected $3, got $2)"; fi; }
json() { sed -n "s/.*\"$1\":\"\{0,1\}\([^,\"}]*\).*/\1/p" | head -1; }

EMAIL="smoke-$(date +%s)@example.com"
TOKEN=$(curl -s -H 'Content-Type: application/json' -d "{\"email\":\"$EMAIL\",\"password\":\"password123\"}" \
  "$BASE/api/v1/auth/register" | json accessToken)
[ -n "$TOKEN" ] || { echo "Cannot register; is the backend running at $BASE?"; exit 1; }
AUTH="Authorization: Bearer $TOKEN"
create() { curl -s -H "$AUTH" -H 'Content-Type: application/json' -d "$1" "$BASE/api/v1/links"; }
code()   { curl -s -o /dev/null -w '%{http_code}' "$@"; }
ALIAS="smoke$(date +%s)"

echo "1. Create -> redirect -> click event -> async aggregate -> dashboard"
ID=$(create "{\"destinationUrl\":\"https://example.com/smoke\",\"customAlias\":\"$ALIAS\"}" | json id)
check "link created" "$([ -n "$ID" ] && echo yes)" yes
check "redirect returns 302" "$(code "$BASE/r/$ALIAS")" 302
check "Location header" "$(curl -s -o /dev/null -w '%{redirect_url}' "$BASE/r/$ALIAS")" "https://example.com/smoke"
TOTAL=0
for i in $(seq 1 30); do
  TOTAL=$(curl -s -H "$AUTH" "$BASE/api/v1/links/$ID/analytics/summary" | json totalClicks)
  [ "$TOTAL" = "2" ] && break; sleep 1
done
check "2 clicks aggregated asynchronously" "$TOTAL" 2

echo "2. Disabled and expired links never redirect"
curl -s -o /dev/null -X POST -H "$AUTH" "$BASE/api/v1/links/$ID/disable"
check "disabled link -> 410 (cache updated)" "$(code "$BASE/r/$ALIAS")" 410
EXP=$(date -u -d '+2 seconds' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -v+2S +%Y-%m-%dT%H:%M:%SZ)
create "{\"destinationUrl\":\"https://example.com\",\"customAlias\":\"${ALIAS}x\",\"expiresAt\":\"$EXP\"}" >/dev/null
check "expiring link before expiry -> 302" "$(code "$BASE/r/${ALIAS}x")" 302
sleep 3
check "same link after expiry -> 410" "$(code "$BASE/r/${ALIAS}x")" 410

echo "3. Errors and ownership"
check "unknown code -> 404" "$(code "$BASE/r/doesNotExist0")" 404
check "malformed code -> 400" "$(code "$BASE/r/bad%20code")" 400
check "unsafe URL rejected -> 400" "$(code -H "$AUTH" -H 'Content-Type: application/json' -d '{"destinationUrl":"javascript:alert(1)"}' "$BASE/api/v1/links")" 400
OTHER=$(curl -s -H 'Content-Type: application/json' -d "{\"email\":\"o$EMAIL\",\"password\":\"password123\"}" "$BASE/api/v1/auth/register" | json accessToken)
check "other user cannot read link -> 404" "$(code -H "Authorization: Bearer $OTHER" "$BASE/api/v1/links/$ID")" 404
check "other user cannot read analytics -> 404" "$(code -H "Authorization: Bearer $OTHER" "$BASE/api/v1/links/$ID/analytics/summary")" 404
check "no token -> 401" "$(code "$BASE/api/v1/links")" 401

echo
echo "Result: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
