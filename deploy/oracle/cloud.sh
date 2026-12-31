#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
mkdir -p private/backups
exec 9>private/lock
flock -n 9 || { echo "Another maintenance operation is active" >&2; exit 1; }

dc() { docker compose --env-file private/settings "$@"; }
sql() { dc exec -T db psql -XqAt -v ON_ERROR_STOP=1 -U postgres -d "$1"; }
backup() {
    local file
    file="private/backups/$(date -u +%Y%m%dT%H%M%SZ).dump"
    dc exec -T db pg_dump -U postgres -d sahara -Fc > "$file.partial"
    dc exec -T db pg_restore --list < "$file.partial" >/dev/null
    mv "$file.partial" "$file"
    # Keep the most recent seven successful dumps.
    mapfile -t dumps < <(find private/backups -type f -name '*.dump' | sort -r)
    for old in "${dumps[@]:7}"; do rm -- "$old"; done
    echo "$file"
}

case "${1:-}" in
    deploy)
        host=${2:?Supply the public DNS hostname}
        if [[ "$host" != localhost && ! "$host" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?([.][a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]]; then
            echo "Expected a hostname without scheme or path" >&2
            exit 1
        fi
        if [[ ! -f private/settings ]]; then
            {
                printf 'SITE=%s\n' "$host"
                if [[ "$host" == localhost ]]; then echo BIND_IP=127.0.0.1; fi
                for key in POSTGRES_PASSWORD OWNER_PASSWORD APP_PASSWORD; do
                    printf '%s=' "$key"
                    openssl rand -hex 32
                done
            } > private/settings.new
            openssl rand -hex 24 > private/initial-admin
            mv private/settings.new private/settings
        fi
        grep -Fxq "SITE=$host" private/settings || { echo "Hostname differs from private/settings" >&2; exit 1; }
        if ! grep -q '^SAHARA_DATA_KEY=' private/settings; then
            key=$(openssl rand -hex 32)
            printf 'SAHARA_DATA_KEY=%s\n' "$key" >> private/settings
        fi
        dc build db app
        dc pull edge
        if [[ -n "$(dc ps -q db)" ]]; then backup; fi
        dc stop edge app
        dc up -d --wait db
        dc run --rm --no-deps --pull never migrate
        sql sahara < ../grants.sql
        if [[ "$(sql sahara <<< "SELECT count(*) FROM operators WHERE role='ADMIN'")" == 0 ]]; then
            BOOTSTRAP_PASSWORD="$(cat private/initial-admin)" dc up --wait -d --no-deps app
        fi
        # Recreate after bootstrap so the public service never retains the password.
        unset BOOTSTRAP_PASSWORD
        dc up --wait -d --no-deps app
        dc up --wait -d --no-deps --force-recreate edge
        ;;
    backup) backup ;;
    drill)
        dump=$(backup)
        database="drill_$(openssl rand -hex 6)"
        dc exec -T db createdb -U postgres "$database"
        trap 'dc exec -T db dropdb -U postgres "$database"' EXIT
        dc exec -T db pg_restore --exit-on-error -U postgres -d "$database" < "$dump"
        result=$(sql "$database" < ../checks.sql)
        [[ -z "$result" ]] || { echo "Consistency check failed" >&2; exit 1; }
        if [[ "${GITHUB_ACTIONS:-}" == true && "${SAHARA_DRILL_FIXTURE:-}" == 1 ]]; then
            [[ "$(sql "$database" <<< "SELECT count(*) FROM requests r JOIN allocations a ON a.request_id=r.id JOIN supplies s ON s.id=a.supply_id WHERE r.state='RESERVED' AND r.quantity=2 AND a.quantity=2 AND s.reserved=2 AND s.total=3")" == 1 ]]
        fi
        echo "Restore and consistency checks passed"
        ;;
    *) echo "Usage: bash cloud.sh deploy HOSTNAME | backup | drill" >&2; exit 2 ;;
esac
