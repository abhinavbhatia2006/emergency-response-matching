#!/usr/bin/env bash
# Run as postgres inside a disposable PostGIS container containing synthetic data.
set -euo pipefail
[[ ${SAHARA_DRILL:-} == disposable && "$(id -un)" == postgres && -f /.dockerenv ]]
root=$(mktemp -d /tmp/sahara-recovery.XXXXXXXX)
export PGHOST="$root" PGUSER=postgres PGDATABASE=postgres
mkdir "$root/archive"
cleanup() {
  for node in writer replica restored; do
    if [[ -f "$root/$node/postmaster.pid" ]]; then
      pg_ctl -D "$root/$node" -m immediate -w stop || true
    fi
  done
}
trap cleanup EXIT
start() {
  pg_ctl -D "$root/$1" -l "$root/$1.log" -o "-p $2 -k $root -c listen_addresses='' -c archive_mode=$3" -w start ||
    { tail -30 "$root/$1.log"; exit 1; }
}
sql() { psql -XqAt -v ON_ERROR_STOP=1 -p "$1" -c "$2"; }
initdb -D "$root/writer" -A trust --no-locale --encoding=UTF8 >/dev/null
echo "archive_command = 'cp %p $root/archive/%f'" >> "$root/writer/postgresql.conf"
start writer 5611 on
pg_dump -h /var/run/postgresql -p 5432 -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --no-acl |
    psql -Xq -p 5611 -v ON_ERROR_STOP=1 >/dev/null
sql 5611 "CREATE TABLE drill_marker(step integer PRIMARY KEY)"
pg_basebackup -p 5611 -D "$root/restored" -X stream -c fast
pg_verifybackup "$root/restored"
pg_basebackup -p 5611 -D "$root/replica" -X stream -c fast -R
start replica 5612 off
sql 5611 "INSERT INTO drill_marker VALUES (1)"
sql 5611 "SELECT pg_create_restore_point('sahara_before_change')"
sql 5611 "INSERT INTO drill_marker VALUES (2)"
segment=$(sql 5611 "SELECT pg_walfile_name(pg_current_wal_insert_lsn())")
sql 5611 "SELECT pg_switch_wal()"
for _ in {1..60}; do
  if [[ -f "$root/writer/pg_wal/archive_status/$segment.done" && "$(sql 5612 'SELECT count(*) FROM drill_marker')" == 2 ]]; then break; fi
  sleep 1
done
test -f "$root/writer/pg_wal/archive_status/$segment.done"
test "$(sql 5612 'SELECT pg_is_in_recovery()')" = t
test "$(sql 5612 'SELECT count(*) FROM drill_marker')" = 2
# Fence the old writer before promoting its caught-up standby.
pg_ctl -D "$root/writer" -m immediate -w stop
pg_ctl -D "$root/replica" promote -w
sql 5612 "INSERT INTO drill_marker VALUES (3)"
test "$(sql 5612 'SELECT count(*) FROM drill_marker')" = 3
cat >> "$root/restored/postgresql.conf" <<EOF
restore_command = 'cp $root/archive/%f %p'
recovery_target_name = 'sahara_before_change'
recovery_target_action = 'promote'
EOF
touch "$root/restored/recovery.signal"
start restored 5613 off
for _ in {1..30}; do
  if [[ "$(sql 5613 'SELECT pg_is_in_recovery()')" == f ]]; then break; fi
  sleep 1
done
test "$(sql 5613 'SELECT pg_is_in_recovery()')" = f
test "$(sql 5613 'SELECT array_agg(step) FROM drill_marker')" = '{1}'
for port in 5612 5613; do
  result=$(psql -XqAt -v ON_ERROR_STOP=1 -p "$port" -f /tmp/sahara-checks.sql)
  test -z "$result"
  test "$(sql "$port" 'SELECT count(*) FROM requests')" -gt 0
done
echo 'Standby promotion and named point-in-time recovery passed'
