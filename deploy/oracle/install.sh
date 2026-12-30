#!/usr/bin/env bash
# On a dedicated Ubuntu host, from a reviewed checkout under /opt/sahara.
set -euo pipefail
cd "$(dirname "$0")"
[[ $EUID == 0 && "$PWD" == /opt/sahara/deploy/oracle ]] || {
    echo "Run as root in /opt/sahara/deploy/oracle" >&2
    exit 1
}
source /etc/os-release
[[ "$ID" == ubuntu && "$VERSION_ID" == 24.04 && "$(uname -m)" == aarch64 ]]
host=${1:?Supply a public DNS hostname}
getent ahostsv4 "$host" >/dev/null
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y docker.io docker-compose-v2 docker-buildx openssl ca-certificates curl
systemctl enable --now docker
bash cloud.sh deploy "$host"
install -m 0644 sahara-backup.service sahara-backup.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now sahara-backup.timer
bash cloud.sh drill
curl -fsS --retry 12 --retry-all-errors --retry-delay 5 --max-time 10 "https://$host/" >/dev/null
echo "HTTPS ready at https://$host/"
