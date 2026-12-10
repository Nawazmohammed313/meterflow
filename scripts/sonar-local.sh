#!/usr/bin/env bash
# Local SonarQube scan (meterflow) — Java only. See docs/SONAR.md.
#   1. Starts the local SonarQube container (Compose profile "sonar").
#   2. Waits for it to report UP.
#   3. Runs the build + tests + JaCoCo coverage, then `mvn sonar:sonar`.
# Needs: docker compose, the Maven wrapper (./mvnw, JDK 21) or mvn, curl,
# and SONAR_TOKEN in .env
# (create it at http://localhost:9000 under My Account > Security after
# the first login admin / admin — change that password immediately).
# The token is read from the environment / .env only; never put one in
# this script or in any committed file. For the repo-wide scan (Java +
# TypeScript), use the sonar-scanner CLI
# against the same server instead — see docs/SONAR.md.
set -euo pipefail
cd "$(dirname "$0")/.."

for cmd in docker curl; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "sonar-local.sh: $cmd is not installed" >&2; exit 1; }
done
if [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi
: "${SONAR_HOST_URL:=http://localhost:9000}"
if [ -z "${SONAR_TOKEN:-}" ]; then
  echo "sonar-local.sh: SONAR_TOKEN is not set. Create a token at $SONAR_HOST_URL" >&2
  echo "  (My Account > Security) and put it in .env as SONAR_TOKEN." >&2
  exit 1
fi

docker compose --profile sonar up -d sonarqube
echo "Waiting for SonarQube at $SONAR_HOST_URL ..."
for _ in $(seq 1 24); do
  if curl -fsS "$SONAR_HOST_URL/api/system/status" 2>/dev/null | grep -q '"status":"UP"'; then
    break
  fi
  sleep 10
done
curl -fsS "$SONAR_HOST_URL/api/system/status" | grep -q '"status":"UP"' \
  || { echo "sonar-local.sh: SonarQube did not come UP at $SONAR_HOST_URL" >&2; exit 1; }

MVN=./mvnw
[ -x ./mvnw ] || MVN=mvn
$MVN -B verify sonar:sonar -Dsonar.host.url="$SONAR_HOST_URL" -Dsonar.token="$SONAR_TOKEN"
echo "SonarQube dashboard: $SONAR_HOST_URL/dashboard?id=Nawazmohammed313_meterflow"
