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
kubectl kustomize deploy/kubernetes |
  sed "s|image: registry.example.invalid/sahara:.*|image: $image|" | k apply -f -
ready() {
  k wait --for="jsonpath={.status.readyReplicas}=$1" deployment/sahara --timeout=360s
  k rollout status deployment/sahara --timeout=360s
}
ready 3
# Exercise HPA reconciliation by raising the floor, independently of CPU metrics.
k patch hpa sahara --type=merge -p '{"spec":{"minReplicas":4}}'
ready 4
victim=$(k get pods -l app.kubernetes.io/name=sahara -o jsonpath='{.items[0].metadata.name}')
k delete pod "$victim" --wait=true
ready 4
k wait --for=condition=Ready pods -l app.kubernetes.io/name=sahara --timeout=180s
k get pods,hpa,pdb
k exec deployment/sahara -- wget -qO- http://127.0.0.1:8080/actuator/health/readiness | grep -q '"UP"'
