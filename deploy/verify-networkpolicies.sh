#!/usr/bin/env bash
# Verifies the inner wall (ADR-0014): NetworkPolicies in the identity-provider
# namespace. Each case starts a throwaway pod in the namespace and tries one
# connection.
#
#   OPEN    = the TCP connection (or HTTP request) succeeded
#   BLOCKED = the connection timed out (kube-router drops the packets)
#
# A pod carrying the label of an allowed client (e.g. app=keycloak) is used as
# the positive control: it proves the probe itself works, so BLOCKED means
# "policy", not "broken test". It also shows what the policies trust: a label.
set -u

NS="${NAMESPACE:-identity-provider}"
CURL_IMAGE="${CURL_IMAGE:-curlimages/curl}"
PG_IMAGE="${PG_IMAGE:-postgres:17-alpine}"
passed=0
failed=0
n=0

# run_probe LABELS IMAGE COMMAND -> prints the command's stdout
run_probe() {
  local labels="$1" image="$2" cmd="$3"
  n=$((n + 1))
  local args=(-n "$NS" "np-probe-$$-$n" --rm -i -q --restart=Never --image="$image")
  [ -n "$labels" ] && args+=(--labels="$labels")
  # Give kube-router a moment to add the new probe pod's IP to its NetworkPolicy ipsets
  # (noticeable once Argo CD's own NetworkPolicies are also present in the cluster).
  kubectl run "${args[@]}" --command -- sh -c "sleep 2; $cmd" 2>/dev/null | tr -d '\r'
}

report() {
  local expected="$1" actual="$2" desc="$3"
  if [ "$actual" = "$expected" ]; then
    passed=$((passed + 1)); printf 'PASS  %-8s %s\n' "$actual" "$desc"
  else
    failed=$((failed + 1)); printf 'FAIL  %-8s %s  (expected %s)\n' "$actual" "$desc" "$expected"
  fi
}

# check_pg EXPECTED LABELS  (Postgres protocol via pg_isready)
check_pg() {
  local expected="$1" labels="$2"
  local out
  out=$(run_probe "$labels" "$PG_IMAGE" \
    'if pg_isready -q -h postgres -p 5432 -t 3; then echo OPEN; else echo BLOCKED; fi')
  report "$expected" "${out:-ERROR}" "postgres:5432 from ${labels:-unlabeled pod}"
}

# check_http EXPECTED LABELS URL  (any HTTP status = OPEN, 000 = BLOCKED)
check_http() {
  local expected="$1" labels="$2" url="$3"
  local out
  out=$(run_probe "$labels" "$CURL_IMAGE" \
    "code=\$(curl -s -o /dev/null --connect-timeout 3 -m 5 -w '%{http_code}' $url); \
     if [ \"\$code\" = 000 ]; then echo BLOCKED; else echo OPEN; fi")
  report "$expected" "${out:-ERROR}" "$url from ${labels:-unlabeled pod}"
}

echo "NetworkPolicy check in namespace $NS (each case starts a pod; ~10 s each)"

echo "--- postgres: only keycloak"
check_pg   BLOCKED ""
check_pg   BLOCKED "app=identity-provider"
check_pg   OPEN    "app=keycloak"

echo "--- keycloak: 8080 for facade/bootstrap, 9000 for bootstrap (and Prometheus, not probed here)"
check_http BLOCKED ""                              http://keycloak:8080/realms/master
check_http OPEN    "app=identity-provider"         http://keycloak:8080/realms/master
check_http OPEN    "app=identity-provider-bootstrap" http://keycloak:8080/realms/master
check_http BLOCKED ""                              http://keycloak:9000/health/ready
check_http BLOCKED "app=identity-provider"         http://keycloak:9000/health/ready
check_http OPEN    "app=identity-provider-bootstrap" http://keycloak:9000/health/ready

echo "--- identity-provider: 8080 for Traefik only, 9000 for Prometheus only"
check_http BLOCKED ""                              http://identity-provider:8080/v1/tenants/acme/users
check_http BLOCKED "app=keycloak"                  http://identity-provider:8080/v1/tenants/acme/users
check_http BLOCKED ""                              http://identity-provider:9000/actuator/health
check_http BLOCKED "app=keycloak"                  http://identity-provider:9000/actuator/prometheus
# Prometheus's label alone is not enough: the rule also requires the monitoring namespace.
check_http BLOCKED "app.kubernetes.io/name=prometheus" http://identity-provider:9000/actuator/prometheus

echo "--- $passed passed, $failed failed"
[ "$failed" -eq 0 ]
