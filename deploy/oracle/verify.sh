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
for endpoint in maps team requests review account/reset-key; do
    test "$(get -b private/cookies -o /dev/null -w '%{http_code}' "https://localhost/api/$endpoint")" = 403
done
test "$(get -b private/cookies -H 'Content-Type: application/json' -H 'X-Sahara: 1' -d '{}' -o /dev/null -w '%{http_code}' https://localhost/api/supplies)" = 403
test "$(dc exec -T db psql -U postgres -d sahara -Atc "SELECT has_table_privilege('sahara_app','events','DELETE') OR has_schema_privilege('sahara_app','public','CREATE')")" = f
post() {
    get -fb private/cookies -H 'Content-Type: application/json' -H 'X-Sahara: 1' \
        -H "Idempotency-Key: $(cat /proc/sys/kernel/random/uuid)" --data-binary "$2" "https://localhost/api/$1"
}
otp=$(printf '{"password":"%s"}' "$(cat private/initial-admin)" |
    get -fb private/cookies -H 'Content-Type: application/json' -H 'X-Sahara: 1' --data-binary @- \
        https://localhost/api/account/authenticator | python3 -c '
import sys, time, hmac, json, base64
seed = base64.b32decode(json.load(sys.stdin)["secret"])
digest = hmac.digest(seed, (int(time.time())//30).to_bytes(8, "big"), "sha1")
offset = digest[-1] & 15
print("%06d" % ((int.from_bytes(digest[offset:offset+4],"big") & 0x7fffffff)%1000000))
')
post account/authenticator/confirm "{\"code\":\"$otp\"}" >/dev/null
unset otp
get -fb private/cookies https://localhost/api/maps | grep -q OSM
post supplies '{"item":"MEAL","label":"Depot","location":{"site":"Depot","lat":25,"lon":80},"total":3}' >/dev/null
post requests '{"item":"MEAL","label":"Drill","location":{"site":"Drill","lat":25,"lon":80},"quantity":2,"priority":"NORMAL","radiusKm":10}' >/dev/null
for i in {1..30}; do
    if get -fb private/cookies https://localhost/api/requests | grep -q RESERVED; then break; fi
    sleep 1
done
SAHARA_DRILL_FIXTURE=1 bash cloud.sh drill
bash cloud.sh deploy localhost
get --retry 5 --retry-connrefused -fb private/cookies https://localhost/api/session | grep -q ADMIN
