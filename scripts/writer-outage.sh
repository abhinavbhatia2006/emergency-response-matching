#!/usr/bin/env bash
# Only the ephemeral Compose stack built by the acceptance job.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux && ${SAHARA_DRILL:-} == disposable ]]
base=http://127.0.0.1:8080
request() {
  curl --max-time 10 -sS -o /dev/null -w '%{http_code}' -b 'sahara_session=synthetic' "$base$1"
}
probe() {
  curl --max-time 10 -sS -o /dev/null -w '%{http_code}' "$base/actuator/health/$1"
}
[[ $(probe readiness) == 200 && $(request /api/session) == 401 ]]
app=$(docker compose ps -q app)
test -n "$app"
started=$(docker inspect -f '{{.State.StartedAt}}' "$app")
trap 'docker compose start db' EXIT
docker compose stop -t 15 db
[[ $(probe liveness) == 200 ]]
[[ $(probe readiness) == 503 ]]
[[ $(request /api/session) == 503 ]]
docker compose start db
trap - EXIT
for attempt in {1..30}; do
  if [[ $(probe readiness) == 200 ]]; then break; fi
  sleep 1
done
[[ $(probe readiness) == 200 && $(request /api/session) == 401 ]]
test "$(docker inspect -f '{{.State.StartedAt}}' "$app")" = "$started"
result=$(docker compose exec -T db psql -XqAt -U sahara -d sahara -v ON_ERROR_STOP=1 < deploy/checks.sql)
test -z "$result"
echo "Writer outage and application recovery verified"
