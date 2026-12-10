// meterflow load test — REST ingest + batch + cursor-paginated reads (k6).
// Run:  k6 run load-tests/k6-ingest.js
// Env:  BASE_URL (default http://localhost:8080), VUS, DURATION
// What it measures: ingest throughput, p50/p95/p99 latency, error rate,
// and — importantly for this service — the duplicate rate: every VU
// re-sends a fixed transaction_id on its second request, so a correct
// system shows those as DUPLICATE (200), never as double-counted usage.
// The batch scenario checks per-event isolation (one bad event must not
// fail the batch), and the usage-page scenario walks the cursor path.
// No results are claimed in this repo unless they appear in
// load-tests/RESULTS.md with method + hardware. See that file first.
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export const options = {
  vus: Number(__ENV.VUS || 20),
  duration: __ENV.DURATION || '60s',
  thresholds: {
    // Targets only — not measured results. See RESULTS.md.
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<500'],
  },
};

function eventPayload(txn, subject) {
  return JSON.stringify({
    transaction_id: txn,
    subject: subject,
    type: 'api_calls',
    value: 1,
    occurred_at: new Date().toISOString(),
    properties: { endpoint: '/v1/search' },
  });
}

export default function () {
  const params = {
    headers: { 'Content-Type': 'application/json', 'X-Api-Key': 'load-test-key' },
  };
  const subject = `customer-load-${__VU % 5}`;
  const roll = Math.random();

  if (roll < 0.7) {
    // Single ingest + deliberate retry of the same transaction_id.
    const txn = `txn-load-${__VU}-${__ITER}`;
    const payload = eventPayload(txn, subject);
    const first = http.post(`${BASE_URL}/api/v1/events`, payload, params);
    check(first, { 'first ingest accepted (202)': (r) => r.status === 202 });

    // Deliberate retry of the same transaction_id: must be DUPLICATE (200),
    // never a second count.
    const retry = http.post(`${BASE_URL}/api/v1/events`, payload, params);
    check(retry, { 'retry is duplicate (200)': (r) => r.status === 200 });
  } else if (roll < 0.85) {
    // Batch of 10, one of which is a duplicate of the first: the batch
    // must still be 202 with a per-event DUPLICATE result, not a 500.
    const events = [];
    for (let i = 0; i < 10; i++) {
      events.push(JSON.parse(eventPayload(`txn-batch-${__VU}-${__ITER}-${i}`, subject)));
    }
    events.push(events[0]);
    const res = http.post(`${BASE_URL}/api/v1/events/batch`, JSON.stringify(events), params);
    check(res, { 'batch accepted (202)': (r) => r.status === 202 });
    if (res.status === 202) {
      const results = res.json();
      check(res, { 'batch has a duplicate result': () => results.some((r) => r.status === 'DUPLICATE') });
    }
  } else {
    // Cursor-paginated usage read: first page, then follow nextCursor once.
    const from = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    const to = new Date().toISOString();
    const first = http.get(
      `${BASE_URL}/api/v1/usage/${subject}/page?metric=api_calls&window=HOURLY&from=${from}&to=${to}&limit=24`,
      params
    );
    check(first, { 'usage page 200': (r) => r.status === 200 });
    if (first.status === 200) {
      const next = first.json('nextCursor');
      if (next) {
        const second = http.get(
          `${BASE_URL}/api/v1/usage/${subject}/page?metric=api_calls&window=HOURLY&from=${from}&to=${to}&limit=24&cursor=${encodeURIComponent(next)}`,
          params
        );
        check(second, { 'usage page 2 200': (r) => r.status === 200 });
      }
    }
  }

  sleep(0.1);
}
