#!/usr/bin/env bash
# meterflow demo replay — synthetic events only.
# Usage: ./scripts/demo.sh [base-url]
# Signs in as demo-owner (demo issuer, local only), sends every event
# in demo-events.jsonl with the JWT (plus the seeded demo API key for
# customer-acme events only — the key is scoped to that subject),
# then deliberately re-sends the first event to show the DUPLICATE /
# idempotency behaviour, then queries the hourly aggregate, the
# 5-minute slow-path window, the reconciliation report, and the ledger
# hash chain for customer-acme. Also shows the unauthenticated 401 and
# the wrong-role 403 (demo-reader cannot ingest).
set -euo pipefail

BASE="${1:-http://localhost:8080}"
API_KEY="${METERFLOW_API_KEY:-demo-key-001}"
OWNER_PASSWORD="${DEMO_PASSWORD_DEMO_OWNER:-Demo-Owner-2026!}"
READER_PASSWORD="${DEMO_PASSWORD_DEMO_READER:-Demo-Reader-2026!}"

echo "== health =="
curl -s "$BASE/actuator/health"; echo

echo "== unauthenticated call is 401 =="
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/api/v1/usage/customer-acme?metric=api_calls&window=HOURLY&from=2026-12-09T00:00:00Z&to=2026-12-11T00:00:00Z"

echo "== sign in as demo-owner =="
TOKEN=$(curl -s -X POST "$BASE/auth/demo/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"demo-owner\",\"password\":\"$OWNER_PASSWORD\"}" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
echo "token acquired (${#TOKEN} chars)"

echo "== ingesting demo events =="
# The seeded demo API key is scoped to customer-acme only
# (ApiKeyService.seedDemoKey); sending it with a customer-globex event
# is a 403. The key is optional — the JWT alone authenticates — so it
# is sent only for customer-acme events. (This was the demo.sh
# failure: globex events came back 403 while acme events worked.)
while IFS= read -r line; do
  [ -n "$line" ] || continue
  SUBJ=$(printf '%s' "$line" | python3 -c 'import json,sys; print(json.load(sys.stdin)["subject"])')
  if [ "$SUBJ" = "customer-acme" ]; then
    curl -s -X POST "$BASE/api/v1/events" \
      -H "Authorization: Bearer $TOKEN" \
      -H 'Content-Type: application/json' \
      -H "X-Api-Key: <redacted>" \
      -d "$line"; echo
  else
    curl -s -X POST "$BASE/api/v1/events" \
      -H "Authorization: Bearer $TOKEN" \
      -H 'Content-Type: application/json' \
      -d "$line"; echo
  fi
done < "$(dirname "$0")/demo-events.jsonl"

echo "== deliberate duplicate (first event again) =="
head -n 1 "$(dirname "$0")/demo-events.jsonl" | while IFS= read -r line; do
  curl -s -X POST "$BASE/api/v1/events" \
    -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' \
    -H "X-Api-Key: <redacted>" \
    -d "$line"; echo
done

echo "== hourly usage: customer-acme / api_calls =="
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/usage/customer-acme?metric=api_calls&window=HOURLY&from=2026-12-09T00:00:00Z&to=2026-12-11T00:00:00Z"; echo

echo "== 5-minute slow-path window: customer-acme / api_calls (ADR-0015) =="
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/usage/customer-acme?metric=api_calls&window=FIVE_MINUTE&from=2026-12-09T18:00:00Z&to=2026-12-09T19:00:00Z"; echo

echo "== reconciliation: raw events vs slow path vs fast path (ADR-0017) =="
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/reconciliation?subject=customer-acme&metric=api_calls&from=2026-12-09T18:00:00Z&to=2026-12-09T18:05:00Z"; echo

echo "== ledger hash chain: customer-acme / api_calls (ADR-0017) =="
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/reconciliation/ledger/customer-acme?metric=api_calls"; echo

echo "== entitlements: customer-acme =="
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/entitlements/customer-acme"; echo

echo "== wrong-role check: demo-reader cannot ingest (expect 403) =="
READER_TOKEN=$(curl -s -X POST "$BASE/auth/demo/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"demo-reader\",\"password\":\"$READER_PASSWORD\"}" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
head -n 1 "$(dirname "$0")/demo-events.jsonl" | while IFS= read -r line; do
  curl -s -o /dev/null -w '%{http_code}\n' -X POST "$BASE/api/v1/events" \
    -H "Authorization: Bearer $READER_TOKEN" \
    -H 'Content-Type: application/json' \
    -H "X-Api-Key: <redacted>" \
    -d "$line"
done
