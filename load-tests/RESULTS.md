# Load-test results

## Status: not yet measured — no numbers are claimed here

No load test has been run against meterflow in this repository's build
environment, because that environment has no Java, Maven, or Docker
available to run the service (see the note in the README's Performance
section). **There are no p99 / latency / throughput numbers in this
file, and none are claimed anywhere in this repo.** Any p99 figure you
see elsewhere for this project is a *target*, not a measurement.

## Targets (not results)

| Metric | Target | Why |
| --- | --- | --- |
| Ingest p99 latency | < 500 ms | Keeps the synchronous ingest + aggregate + credit path inside a normal API budget at portfolio scale |
| Error rate (`http_req_failed`) | < 1% | Excludes `429` rate-limit responses, which are a correct outcome, not an error |
| Duplicate handling | 100% of retries return `DUPLICATE` (200) and change no aggregate | The headline guarantee; verified by test, not only by load |

## How to reproduce (and record a real result here)

Prerequisites: Docker + Docker Compose, k6.

```bash
docker compose up --build -d
# wait for http://localhost:8080/actuator/health to report UP
k6 run load-tests/k6-ingest.js
# or, e.g.: VUS=50 DURATION=5m BASE_URL=http://localhost:8080 k6 run load-tests/k6-ingest.js
docker compose down
```

When you run it, append a dated entry below with **all** of:

- Date, k6 version, VUS / duration / scenario
- Hardware: CPU model + cores, RAM, local vs cloud, Docker Desktop vs Linux
- The service's environment: `docker compose` on that machine, default
  rate limit (600/min/key) — raise it for a load run or use one API key
  per VU, otherwise `429`s will dominate the result
- Measured: requests, req/s, p50 / p95 / p99 latency, error rate,
  duplicate-retry outcomes, and the aggregate check from
  `scripts/reconcile.sql` (aggregates must equal raw-event sums after
  the run, or the run found a bug — report that, do not hide it)

## Results log

*(none yet — add the first dated entry using the format above)*

### Note — Dec 2026 scalability pass (ADR-0012), no Java run yet

The k6 script (`load-tests/k6-ingest.js`) was extended in Dec 2026
(ingest + retry scenario, batch with a duplicate, cursor-page walk on
the usage endpoint) and the API gained cursor pagination, a durable
DLQ, and the observability wiring in `docs/observability.md`. None
of that has been run against a live stack in this environment — there
is no Docker/Java here to run it. The extended script is
syntax-checked (`node --check`) only. The first real run still
belongs in the log above, with the date, hardware, and k6 version
recorded, and the duplicate-retry outcome is the headline guarantee
to verify under load, not just in unit tests.
