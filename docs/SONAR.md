# Static analysis — SonarQube / SonarCloud (meterflow)

Static analysis for meterflow covers Java, TypeScript. There is one quality
gate, and it is the Sonar default ("Sonar way") — it is not weakened
anywhere in this repo:

- **New code:** no new bugs, no new vulnerabilities, no new security
  hotspots left unreviewed, no new code smells above the default
  threshold, and coverage on new code (Sonar default: 80%).
- **Overall code:** the gate is on new code, so pre-existing issues do
  not block a PR — but they are listed below and fixed when touched.

## What runs where

| Where | What it analyses | How |
| --- | --- | --- |
| CI (`sonar` job in `.github/workflows/ci.yml`) | Everything: Java + TypeScript | SonarCloud scan action, driven by `sonar-project.properties`; waits for the quality gate and fails the job when it is red |
| Local, Java only | Java | `./mvnw verify sonar:sonar` (plugin in `pom.xml`), or `scripts/sonar-local.sh` |
| Local, everything | Java + TypeScript | `sonar-scanner` CLI against a local SonarQube (see below) |

## Local SonarQube (Docker Compose)

```bash
cp .env.example .env        # once; then set SONAR_TOKEN (below)
docker compose --profile sonar up -d sonarqube
# Dashboard: http://localhost:9000 (first login admin / admin — change it immediately)
# Java-only scan:
scripts/sonar-local.sh
# or by hand:
./mvnw verify sonar:sonar -Dsonar.host.url=http://localhost:9000 -Dsonar.token="$SONAR_TOKEN"
```

The `sonarqube` service is opt-in (`profiles: ["sonar"]`) so a plain
`docker compose up` is unchanged. It uses the embedded H2 database and
is for local evaluation only — CI uses SonarCloud instead. Get a token
at `http://localhost:9000` under My Account > Security, and put it in
`.env` as `SONAR_TOKEN`. `.env` is git-ignored; **never commit a token**.

## SonarCloud (CI)

1. In SonarCloud, create a project with key `Nawazmohammed313_meterflow` in
   organization `nawazmohammed313` (or change `sonar.organization` in
   `sonar-project.properties` and `pom.xml` to match your organisation).
2. Add the project's token as the `SONAR_TOKEN` repository secret.
3. Push a PR: the `sonar` job runs the build + tests + JaCoCo coverage,
   then the scan, and fails if the quality gate is red. SonarCloud
   decorates the PR with the findings.

Until step 2 is done the `sonar` job fails with a clear
"`SONAR_TOKEN` secret is not set" message — that is intentional: the
gate must be configured, not silently skipped.

## Configuration

- `pom.xml` — `sonar-maven-plugin` (3.11.0.4183) plus
  `sonar.*` properties: `projectKey`, `organization`, `host.url`
  (default `http://localhost:9000`, overridden in CI),
  `coverage.jacoco.xmlReportPaths`, `exclusions`.
- `sonar-project.properties` — the repo-wide scanner config: sources,
  tests, `sonar.java.binaries`, JaCoCo XML paths, exclusions
  (`node_modules`, `.next`, `target`, generated code, `next-env.d.ts`).
  No token is in this file or in `pom.xml`.
- `.env.example` — `SONAR_HOST_URL`, `SONAR_PORT`, `SONAR_TOKEN`,
  `SONAR_PROJECT_KEY`, `SONAR_ORGANIZATION` (placeholders only).

## Findings fixed in this pass (Dec 2026, by inspection)

- Extracted `security/TokenGenerator` — `ApiKeyService` and `RefreshTokenStore` had identical `hash` (SHA-256 hex) and `randomToken` (32-byte `SecureRandom`, base64url) implementations. Both now delegate to the one shared class, which also narrows the old `catch (Exception e)` to the single checked `NoSuchAlgorithmException`.

## Reviewed, intentionally not changed

- `AggregationWorker` vs `KafkaEventConsumer` share a 5-line try/catch/ack/DLQ block — below Sonar's duplication threshold (10+ lines); left as is.
- `DeadLetterPublisher.publishFallback` carries `@SuppressWarnings("unused")` because Resilience4j invokes the fallback reflectively — the annotation is the correct handling, not dead code.
- Kafka/aggregation/rate-limit catch blocks catch broad `Exception` deliberately: a poison record must go to the DLQ and be acked, never stall a partition. Every catch logs or dead-letters.
- `AuthController` (534 lines, 31 endpoints) is large but each endpoint is a thin handler; splitting it without a Sonar complexity report would be churn. The first scan's cognitive-complexity numbers decide whether it splits.
- Test-fixture setup duplicated between `RateLimitServiceTest` / `RateLimitEdgeCasesTest` (~10 lines) is below Sonar's duplication threshold and was left alone.
- `InvitationStore` (24-byte tokens) and `TotpService` (TOTP secrets) generate their own random bytes with different sizes/purposes and were intentionally not folded into `TokenGenerator`.

## Verification status (honest)

- **No Sonar scan has been run for this repo yet.** The environment
  where this was wired has no JVM/Maven, no Docker, and no SonarQube
  server, so `mvn sonar:sonar`, the scanner, and the local SonarQube
  container could not be executed here. The plugin version, property
  names, `sonar-project.properties` paths, CI job, and Compose service
  were checked by reading (XML/YAML parsed; all listed source, test,
  binary, and coverage paths exist on disk), but a real scan is still
  the proof — run it locally (`scripts/sonar-local.sh`) or let the CI
  `sonar` job run on the first PR after the SonarCloud project exists.
- The code fixes above were verified by reading, not by running the
  test suite (no JVM here): run `mvn test` / `mvn verify` before
  claiming a green build. The Python change (`_counted`) was checked
  with `py_compile` plus a semantics harness of the helper.
- `grep` verification in this pass: no `TODO` / `FIXME` / `lorem` in
  project-owned code (only third-party `node_modules`), no real
  secrets or tokens committed, no Apache/MIT licence mentions.

## When `ledger-agent` is built

`ledger-agent` (the queued fourth project) is **not** built here. When
it is built, it gets this same setup from day one: the Maven plugin +
properties (or the equivalent for its stack), a `sonar-project.properties`,
a CI `sonar` job with the same default gate, a local SonarQube option in
its Compose file, and this document.
