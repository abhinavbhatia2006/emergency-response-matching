#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[[ "${GITHUB_ACTIONS:-}" == true && "$(uname -m)" == aarch64 && ! -e private ]]
export COMPOSE_PROJECT_NAME="sahara-test-$GITHUB_RUN_ID"
bash -n install.sh
systemd-analyze verify ./sahara-backup.service ./sahara-backup.timer
dc() { docker compose --env-file private/settings "$@"; }
trap 'dc down -v --remove-orphans' EXIT
bash cloud.sh deploy localhost
dc exec -T edge cat /data/caddy/pki/authorities/local/root.crt > private/ca.pem
get() { curl -sS --cacert private/ca.pem "$@"; }
get --retry 5 --retry-connrefused -f https://localhost/ | grep -qi sahara
test "$(get -o /dev/null -w '%{http_code}' https://localhost/actuator/health)" = 404
test "$(get -o /dev/null -w '%{http_code}' https://localhost/api/team)" = 401
dc exec -T app sh -c 'test -z "$ADMIN_PASSWORD"'
printf '{"login":"admin","password":"%s"}' "$(cat private/initial-admin)" |
    get -f -H 'Content-Type: application/json' -H 'X-Sahara: 1' --data-binary @- \
        -c private/cookies -D private/headers https://localhost/api/session | grep -q ADMIN
grep -qi 'sahara_session=.*Secure.*HttpOnly.*SameSite=Strict' private/headers
get -fb private/cookies https://localhost/api/maps | grep -q OSM
test "$(dc exec -T db psql -U postgres -d sahara -Atc "SELECT has_table_privilege('sahara_app','events','DELETE') OR has_schema_privilege('sahara_app','public','CREATE')")" = f
bash cloud.sh drill
bash cloud.sh deploy localhost
get --retry 5 --retry-connrefused -fb private/cookies https://localhost/api/session | grep -q ADMIN
