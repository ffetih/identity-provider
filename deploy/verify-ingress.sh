#!/bin/sh
# Verifies the public Ingress allowlist (plan §4.3, ADR-0013): invariants I1-I3.
#
#   ROUTED  = Traefik forwarded the request to a backend (any status, any body
#             other than Traefik's own "404 page not found").
#   BLOCKED = no route matched: Traefik answered 404 "404 page not found".
#
# Allowed paths use a tenant that does not exist (ingress-probe), so the check
# needs no data: Keycloak's "Realm does not exist" still proves the path is routed.
#
# From the host:        deploy/verify-ingress.sh
# From inside a pod:    kubectl run ingress-probe --rm -i --restart=Never \
#                         --image=curlimages/curl --command -- sh -s < deploy/verify-ingress.sh
#
# POSIX sh on purpose, so the same file runs in the curl image (busybox sh).
set -u

BASE_URL="${BASE_URL:-http://id.localtest.me:8080}"
PROBE="${PROBE_TENANT:-ingress-probe}"
BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT
passed=0
failed=0

# check EXPECTED PATH [extra curl args...]
check() {
  expected="$1"
  path="$2"
  shift 2
  status=$(curl -sS --path-as-is --max-time 10 -o "$BODY" -w '%{http_code}' "$@" "$BASE_URL$path") || status="ERR"
  if [ "$status" = "404" ] && [ "$(cat "$BODY")" = "404 page not found" ]; then
    actual="BLOCKED"
  elif [ "$status" = "ERR" ] || [ "$status" = "000" ]; then
    actual="UNREACHABLE"
  else
    actual="ROUTED"
  fi
  if [ "$actual" = "$expected" ]; then
    passed=$((passed + 1))
    printf 'PASS  %-8s %-4s %s\n' "$actual" "$status" "$path"
  else
    failed=$((failed + 1))
    printf 'FAIL  %-8s %-4s %s  (expected %s)\n' "$actual" "$status" "$path" "$expected"
  fi
}

echo "Ingress allowlist check against $BASE_URL"

# A freshly started pod can fail its very first DNS lookup or connection while
# its network is still being set up. Wait (up to ~20 s) until the entry point
# answers at all, so that start-up noise isn't reported as a routing failure.
for i in 1 2 3 4 5 6 7 8 9 10; do
  if [ "$(curl -s -o /dev/null --max-time 2 -w '%{http_code}' "$BASE_URL/")" != "000" ]; then
    break
  fi
  echo "Waiting for $BASE_URL to answer ($i/10)"
  sleep 2
done

echo "--- Allowed: Tenant API and tenant OIDC plane"
check ROUTED  "/v1/tenants/$PROBE/users"
check ROUTED  "/realms/$PROBE/.well-known/openid-configuration"
check ROUTED  "/realms/$PROBE/protocol/openid-connect/auth"
check ROUTED  "/realms/$PROBE/protocol/openid-connect/token"
check ROUTED  "/realms/$PROBE/protocol/openid-connect/userinfo"
check ROUTED  "/realms/$PROBE/protocol/openid-connect/certs"
check ROUTED  "/realms/$PROBE/protocol/openid-connect/logout"
check ROUTED  "/realms/$PROBE/login-actions/authenticate"
check ROUTED  "/resources/probe/login/identity-provider/css/login.css"

echo "--- I1: Admin API and Admin Console"
check BLOCKED "/admin/"
check BLOCKED "/admin/master/console/"
check BLOCKED "/admin/realms"
check BLOCKED "/admin/realms/$PROBE/users"
check BLOCKED "/resources/probe/admin/keycloak.v2/index.html"

echo "--- I2: master and platform realms"
for realm in master platform; do
  check BLOCKED "/realms/$realm/.well-known/openid-configuration"
  check BLOCKED "/realms/$realm/protocol/openid-connect/auth"
  check BLOCKED "/realms/$realm/protocol/openid-connect/token"
  check BLOCKED "/realms/$realm/protocol/openid-connect/certs"
  check BLOCKED "/realms/$realm/login-actions/authenticate"
  check BLOCKED "/realms/$realm/account"
done
check BLOCKED "/realms/%6Daster/.well-known/openid-configuration"
check BLOCKED "/realms/MASTER/.well-known/openid-configuration"
check BLOCKED "/realms/$PROBE/../master/.well-known/openid-configuration"
check BLOCKED "/realms/$PROBE/login-actions/../../platform/protocol/openid-connect/token"

echo "--- I3: Operator API and actuator"
check BLOCKED "/v1/operator/whoami"
check BLOCKED "/v1/operator/tenants"
check BLOCKED "/v1/tenants/../operator/tenants"
check BLOCKED "/actuator/health"
check BLOCKED "/actuator/env"

echo "--- Everything else stays closed"
check BLOCKED "/"
check BLOCKED "/v1/tenants"
check BLOCKED "/realms/$PROBE"
check BLOCKED "/realms/$PROBE/account"
check BLOCKED "/realms/$PROBE/protocol/openid-connect/auth/device"
check BLOCKED "/realms/$PROBE/protocol/openid-connect/token/introspect"
check BLOCKED "/realms/$PROBE/clients-registrations/openid-connect"
check BLOCKED "/realms/$PROBE/.well-known/openid-configuration" -H 'Host: other.localtest.me:8080'

echo "--- $passed passed, $failed failed"
[ "$failed" -eq 0 ]
