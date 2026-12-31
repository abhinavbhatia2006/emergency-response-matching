#!/usr/bin/env bash
# Disposable CI cluster only. Never use the runner's existing kubeconfig.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux ]]
export KUBECONFIG="$RUNNER_TEMP/sahara-ci-kubeconfig"
cluster="sahara-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
context="kind-$cluster"
kind="$RUNNER_TEMP/kind"
curl -fsSL --retry 3 https://github.com/kubernetes-sigs/kind/releases/download/v0.33.0/kind-linux-amd64 -o "$kind"
echo "aee6151561422756b764a4ae28e7f44cda5af5a9eead3cc9985112b1de8d8e0d  $kind" | sha256sum -c -
chmod +x "$kind"
"$kind" create cluster --name "$cluster" --wait 150s
k() { kubectl --context "$context" --namespace sahara "$@"; }
finish() {
  if [[ $? != 0 ]]; then
    k get pods,hpa,pdb || true
    k logs -l app.kubernetes.io/name=sahara-worker --tail=30 || true
    k get events --sort-by=.lastTimestamp | tail -30 || true
    k logs -l app.kubernetes.io/name=sahara --tail=30 || true
  fi
  "$kind" delete cluster --name "$cluster"
}
trap finish EXIT

export DATABASE_PASSWORD ADMIN_PASSWORD SAHARA_DATA_KEY
SAHARA_DATA_KEY=$(openssl rand -hex 32)
DATABASE_PASSWORD=$(openssl rand -hex 24)
ADMIN_PASSWORD=$(openssl rand -hex 24)
echo "::add-mask::$SAHARA_DATA_KEY"
echo "::add-mask::$DATABASE_PASSWORD"
echo "::add-mask::$ADMIN_PASSWORD"
docker compose up db -d --wait
db=$(docker compose ps -q db)
docker network connect kind "$db"
ip=$(docker inspect --format '{{(index .NetworkSettings.Networks "kind").IPAddress}}' "$db")
image="sahara:ci-$GITHUB_SHA"
docker build -t "$image" .
"$kind" load docker-image "$image" --name "$cluster"
kubectl --context "$context" create namespace sahara
k apply --dry-run=server -f deploy/ingress.example.yaml
k create secret generic sahara-config \
  --from-literal=SAHARA_DATA_KEY="$SAHARA_DATA_KEY" \
  --from-literal=DATABASE_URL="jdbc:postgresql://$ip:5432/sahara" \
  --from-literal=DATABASE_USER=sahara --from-literal=DATABASE_PASSWORD="$DATABASE_PASSWORD" \
  --from-literal=ADMIN_PASSWORD="$ADMIN_PASSWORD"
# Only the test image reference changes. The database is outside the cluster.
k apply --dry-run=server -f target/sahara.yaml
k apply --dry-run=server -f target/sahara-elastic.yaml
sed "s|image: registry.example.invalid/sahara:.*|image: $image|" target/sahara-isolated.yaml | k apply -f -
test "$(k get hpa sahara -o jsonpath='{.spec.scaleTargetRef.name}')" = sahara
test "$(k get service sahara -o jsonpath='{.spec.selector.app\.kubernetes\.io/name}')" = sahara
ready() {
  k wait --for="jsonpath={.status.readyReplicas}=$1" deployment/sahara --timeout=360s
  k rollout status deployment/sahara --timeout=360s
}
ready 3
k rollout status deployment/sahara-worker --timeout=360s
reply=$(k exec deployment/sahara-worker -- wget -S -O /dev/null http://127.0.0.1:8080/api/mail 2>&1 || true)
grep -q '404' <<< "$reply"

# Keep the public service online while every worker is stopped.
k scale deployment/sahara-worker --replicas=0
workers() { k get pods -l app.kubernetes.io/name=sahara-worker -o name; }
for attempt in {1..60}; do
  remaining=$(workers)
  [[ -z "$remaining" ]] && break
  sleep 2
done
test -z "$remaining"
k exec deployment/sahara -- wget -qO- http://sahara/api/mail
sql() { docker compose exec -T db psql -U sahara -d sahara -v ON_ERROR_STOP=1 -XqAt "$@"; }
sql <<'SQL'
INSERT INTO supplies(item,label,site,position,total)
VALUES('MEAL','Replica drill','Depot','POINT(77 25)'::geography,5);
WITH fixture AS (
    INSERT INTO requests(label,site,position,item,quantity,radius_km,priority)
    VALUES ('Replica drill','Test','POINT(77 25)'::geography,'MEAL',2,2,'NORMAL') RETURNING id
)
INSERT INTO match_queue(request_id) SELECT id FROM fixture;
SQL
sleep 3
test "$(sql -c 'SELECT count(*) FROM match_queue')" = 1
k scale deployment/sahara-worker --replicas=2
k rollout status deployment/sahara-worker --timeout=360s
for attempt in {1..30}; do
  [[ "$(sql -c 'SELECT reserved FROM supplies')" == 2 ]] && break
  sleep 1
done
test "$(sql -c 'SELECT reserved FROM supplies')" = 2
test "$(sql -c 'SELECT count(*) FROM allocations')" = 1
result=$(sql < deploy/checks.sql)
test -z "$result"

# Exercise HPA reconciliation by raising the floor, independently of CPU metrics.
k patch hpa sahara --type=merge -p '{"spec":{"minReplicas":4}}'
ready 4
victim=$(k get pods -l app.kubernetes.io/name=sahara -o jsonpath='{.items[0].metadata.name}')
k delete pod "$victim" --wait=true
ready 4
k wait --for=condition=Ready pods -l app.kubernetes.io/name=sahara --timeout=180s
k get pods,hpa,pdb
k exec deployment/sahara -- wget -qO- http://127.0.0.1:8080/actuator/health/readiness | grep -q '"UP"'

# Force a bad image on a healthy deployment. No registry or cluster credentials required.
before=$(k get deployment sahara-worker -o jsonpath='{.metadata.generation}')
bad="registry.example.invalid/sahara@sha256:$(printf '%064d' 0)"
status=0
python3 scripts/rollout.py --context "$context" --namespace sahara --deployment sahara-worker \
  --image "$bad" --timeout 20 || status=$?
test "$status" = 2
after=$(k get deployment sahara-worker -o jsonpath='{.metadata.generation}')
test "$after" -ge "$((before+2))"
test "$(k get deployment sahara-worker -o jsonpath='{.spec.template.spec.containers[0].image}')" = "$image"
k rollout status deployment/sahara-worker --timeout=360s
# Kind has no production external metrics provider. Exercise the worker HPA floor separately.
k apply -f deploy/elastic/worker-scaling.yaml
test "$(k get hpa sahara-worker -o jsonpath='{.spec.scaleTargetRef.name}')" = sahara-worker
k patch hpa sahara-worker --type=merge -p '{"spec":{"minReplicas":3}}'
k wait --for="jsonpath={.status.readyReplicas}=3" deployment/sahara-worker --timeout=360s
k rollout status deployment/sahara-worker --timeout=360s
ready 4
