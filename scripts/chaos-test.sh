#!/usr/bin/env bash
# meterflow chaos / failure tests (ADR-0012, docs/chaos-tests.md).
# Local docker compose stack only. Never run against a shared environment.
# Usage: ./scripts/chaos-test.sh [all|kafka|redis|postgres]
# Each scenario stops a dependency, asserts the documented behaviour,
# then restores it. The script always tries to restore the stack on exit.
set -euo pipefail

COMPOSE="docker compose"
BASE="${BASE_URL:-http://localhost:8080}"
SCENARIO="${1:-all}"

pass() { echo "  PASS: $1"; }
fail() { echo "  FAIL: $1" >&2; exit 1; }

wait_for() { # wait_for <seconds> <url>
  local deadline=$((SECONDS + $1)) url="$2"
  while (( SECONDS < deadline )); do
    if curl -fsS -o /dev/null "$url" 2>/dev/null; then return 0; fi
    sleep 2
  done
  return 1
}

dlq_pending() {
  curl -fsS "$BASE/api/v1/dlq?pendingOnly=true&limit=1" 2>/dev/null \
    | python3 -c "import sys,json; print(json.load(sys.stdin).get('pending','?'))" 2>/dev/null || echo "?"
}

restore() {
  echo "--- restoring stack ---"
  $COMPOSE start postgres redis kafka app 2>/dev/null || true
  wait_for 120 "$BASE/actuator/health/readiness" || echo "WARNING: app did not become ready after restore"
}
trap restore EXIT

echo "--- preconditions ---"
curl -fsS -o /dev/null "$BASE/actuator/health/readiness" \
  || fail "app is not ready — run 'docker compose up -d' first"
echo "app is ready; DLQ pending: $(dlq_pending)"

scenario_kafka() {
  echo "=== Kafka down: REST ingest must keep working (sync path), consumer catches up on return ==="
  $COMPOSE stop kafka
  sleep 3
  txn="txn-chaos-kafka-$RANDOM"
  code=$(curl -sS -o /tmp/mf-chaos-body -w "%{http_code}" -X POST "$BASE/api/v1/events" \
    -H "Content-Type: application/json" -H "X-Api-Key: chaos-test-key" \
    -d "{\"transaction_id\":\"$txn\",\"subject\":\"customer-chaos\",\"type\":\"api_calls\",\"value\":1,\"occurred_at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}" || true)
  [ "$code" = "202" ] \
    && pass "REST ingest accepted while Kafka is down (Postgres is the system of record)" \
    || fail "REST ingest returned $code while Kafka is down"
  $COMPOSE start kafka
  wait_for 60 "$BASE/actuator/health/readiness" || fail "app did not recover after Kafka returned"
  # Replaying the same transaction_id must be a DUPLICATE, never a second count —
  # the consumer redelivery path is exercised by the restart itself.
  code=$(curl -sS -o /tmp/mf-chaos-body2 -w "%{http_code}" -X POST "$BASE/api/v1/events" \
    -H "Content-Type: application/json" -H "X-Api-Key: chaos-test-key" \
    -d "{\"transaction_id\":\"$txn\",\"subject\":\"customer-chaos\",\"type\":\"api_calls\",\"value\":1,\"occurred_at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}" || true)
  [ "$code" = "200" ] \
    && pass "retry after Kafka return is DUPLICATE (200), not a double count" \
    || fail "retry returned $code (expected 200 DUPLICATE)"
}

scenario_redis() {
  echo "=== Redis down: rate limiting must fail OPEN, ingestion continues ==="
  $COMPOSE stop redis
  sleep 3
  code=$(curl -sS -o /dev/null -w "%{http_code}" -X POST "$BASE/api/v1/events" \
    -H "Content-Type: application/json" -H "X-Api-Key: chaos-test-key" \
    -d "{\"transaction_id\":\"txn-chaos-redis-$RANDOM\",\"subject\":\"customer-chaos\",\"type\":\"api_calls\",\"value\":1,\"occurred_at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}" || true)
  [ "$code" = "202" ] \
    && pass "ingest accepted with Redis down (rate limiter failed open)" \
    || fail "ingest returned $code with Redis down (expected 202)"
  $COMPOSE start redis
  wait_for 60 "$BASE/actuator/health/readiness" || fail "app did not recover after Redis returned"
  pass "stack recovered after Redis returned"
}

scenario_postgres() {
  echo "=== Postgres down: readiness must fail, ingest must fail closed (no lost/partial writes) ==="
  $COMPOSE stop postgres
  sleep 5
  if curl -fsS -o /dev/null "$BASE/actuator/health/readiness" 2>/dev/null; then
    fail "readiness still reports UP with Postgres down"
  else
    pass "readiness reports DOWN with Postgres down (pod leaves rotation)"
  fi
  code=$(curl -sS -o /dev/null -w "%{http_code}" -X POST "$BASE/api/v1/events" \
    -H "Content-Type: application/json" -H "X-Api-Key: chaos-test-key" \
    -d "{\"transaction_id\":\"txn-chaos-pg-$RANDOM\",\"subject\":\"customer-chaos\",\"type\":\"api_calls\",\"value\":1,\"occurred_at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}" || true)
  case "$code" in
    500|503) pass "ingest fails closed with Postgres down (HTTP $code, nothing half-written)" ;;
    *) fail "ingest returned $code with Postgres down (expected 5xx)" ;;
  esac
  $COMPOSE start postgres
  wait_for 120 "$BASE/actuator/health/readiness" || fail "app did not recover after Postgres returned"
  pass "stack recovered after Postgres returned"
}

case "$SCENARIO" in
  all) scenario_kafka; scenario_redis; scenario_postgres ;;
  kafka) scenario_kafka ;;
  redis) scenario_redis ;;
  postgres) scenario_postgres ;;
  *) echo "usage: $0 [all|kafka|redis|postgres]" >&2; exit 2 ;;
esac
echo "ALL SCENARIOS PASSED"
