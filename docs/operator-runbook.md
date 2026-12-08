# Operator Runbook

Step-by-step commands to start the facade locally, sign in as an operator using
the Device Authorization Grant (`operator-cli`), and manage tenants through the
Operator API (`/v1/operator/**`).

## Prerequisites

- PostgreSQL and Keycloak are running (`docker compose up -d`) and bootstrapped
  (`--spring.profiles.active=bootstrap`); see [README.md](../README.md).
- The operator has signed in once at
  `http://localhost:8180/realms/platform/account` and replaced the temporary
  password.
- `curl` and `jq` are installed.

## On the local k3d cluster

The cluster has two doors (ADR-0013):

- **Public door**, `http://id.localtest.me:8080` through the Ingress: the
  Tenant API and tenant sign-in only. `/v1/operator/**`, `/admin/**`, and the
  `master` and `platform` realms answer `404` there.
- **Operator door**, `kubectl port-forward`: the `platform` realm and the
  Operator API.

Open the operator door in a separate terminal and keep it running:

```bash
kubectl -n identity-provider port-forward svc/keycloak 8180:8080 &
kubectl -n identity-provider port-forward svc/identity-provider 8081:8080 9000:9000
```

Then skip section 1 and follow sections 2–6 with two substitutions:

- Keycloak stays `http://localhost:8180` (the `platform` realm's frontend URL),
  so the device login in section 2 works unchanged.
- The facade is `http://localhost:8081` instead of `http://localhost:8080`
  (port 8080 belongs to the k3d load balancer).

Tenant-facing URLs use the public door, for example the token check in
section 3:
`http://id.localtest.me:8080/realms/acme/protocol/openid-connect/token`.

To confirm the public door hides the operator plane, run
`deploy/verify-ingress.sh` (see [deploy/README.md](../deploy/README.md)).

## 1. Start the facade

`source .env` sets `IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET`, and bootstrap
reuses the same value (production config has no default so startup fails fast
if unset).

```bash
./mvnw package -DskipTests
set -a && source .env && set +a
java -jar target/identity-provider-0.1.0-SNAPSHOT.jar
```

In a second terminal, verify the facade is up:

```bash
curl -fsS http://localhost:9000/actuator/health | jq .
```

## 2. Sign in as an operator (`operator-cli` device flow)

1. Request a device code from the `platform` realm:

```bash
DEVICE_JSON=$(curl -fsS -X POST \
  http://localhost:8180/realms/platform/protocol/openid-connect/auth/device \
  -d 'client_id=operator-cli')

echo "$DEVICE_JSON" | jq '{user_code, verification_uri_complete}'
DEVICE_CODE=$(echo "$DEVICE_JSON" | jq -r '.device_code')
```

2. Open `verification_uri_complete` in your browser and sign in with your
   operator account.

3. Exchange the device code for an access token (repeat once after completing
   browser login if Keycloak returns `authorization_pending`):

```bash
OPERATOR_TOKEN=$(curl -fsS -X POST \
  http://localhost:8180/realms/platform/protocol/openid-connect/token \
  -d 'grant_type=urn:ietf:params:oauth:grant-type:device_code' \
  -d 'client_id=operator-cli' \
  -d "device_code=$DEVICE_CODE" | jq -r '.access_token')
```

4. Confirm your identity and roles:

```bash
curl -fsS http://localhost:8080/v1/operator/whoami \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

The operator access token is short-lived (Keycloak's default is 5 minutes); if
a later command returns `401` with `invalid_token`, repeat the device login
above.

## 3. Onboard a tenant

```bash
curl -i -sS -X POST http://localhost:8080/v1/operator/tenants \
  -H "Authorization: Bearer $OPERATOR_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"tenantId":"acme","displayName":"Acme Corp"}'
```

- Returns `201 Created`, `Location: /v1/operator/tenants/acme`, and
  `Cache-Control: no-store`.
- The `managementClient.clientSecret` is returned **once** and never logged
  (I10). Deliver it to the tenant through your out-of-band secret channel.
- If onboarding fails mid-way, the tenant stays in `PROVISIONING` (disabled).
  Re-running the same `POST` resumes onboarding and issues a fresh secret.
- If `201` was lost in transit, retrying returns `409 Conflict`
  (`tenant-already-exists`); use **Rotate credentials** below to issue a new
  secret.
- Newly onboarded tenants automatically use the unbranded `identity-provider`
  login theme (ADR-0010). Tenants onboarded before that theme was introduced
  retain the previous theme until updated in Keycloak.

Verify the tenant's management client can obtain a token:

```bash
curl -fsS -X POST http://localhost:8180/realms/acme/protocol/openid-connect/token \
  -d 'grant_type=client_credentials' \
  -d 'client_id=tenant-management' \
  -d 'client_secret=<CLIENT_SECRET>' | jq '{token_type, expires_in}'
```

From here the tenant backend takes over: see the [Tenant API Guide](tenant-api-guide.md).

## 4. List and inspect tenants

List all managed tenants (sorted by `tenantId`, no secrets):

```bash
curl -fsS http://localhost:8080/v1/operator/tenants \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

Inspect a single tenant:

```bash
curl -fsS http://localhost:8080/v1/operator/tenants/acme \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

## 5. Suspend and reactivate a tenant

Suspend (blocks new sign-ins and token issuance immediately; already-issued
access tokens expire within 300 s):

```bash
curl -fsS -X POST http://localhost:8080/v1/operator/tenants/acme/suspend \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

Reactivate:

```bash
curl -fsS -X POST http://localhost:8080/v1/operator/tenants/acme/activate \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

Both endpoints are idempotent for `READY` tenants and return `409 Conflict`
(`tenant-not-ready`) if a tenant is still in `PROVISIONING`.

## 6. Rotate tenant management credentials

```bash
curl -i -sS -X POST http://localhost:8080/v1/operator/tenants/acme/credentials/rotate \
  -H "Authorization: Bearer $OPERATOR_TOKEN"
```

- Returns `200 OK` with `Cache-Control: no-store` and the new `clientSecret`
  once.
- **Immediate cutover (v1):** the previous secret stops working immediately
  (`401 unauthorized_client`), while access tokens already issued with it remain
  valid for up to 300 s. Deploy the new secret to the tenant backend right away.
- Allowed for both `ACTIVE` and `SUSPENDED` tenants (so a leaked secret can be
  rotated before reactivating); returns `409 Conflict` for `PROVISIONING`.

## Reading the audit log

Every state-changing call to the Operator and Tenant APIs, and every refused
token or missing permission, writes one audit line (ADR-0016). In the cluster
the facade logs JSON, so `jq` can filter it:

```bash
# All audit lines
kubectl -n identity-provider logs deploy/identity-provider | jq -cR 'fromjson? | select(.audit)'

# One tenant, only refusals
kubectl -n identity-provider logs deploy/identity-provider \
  | jq -cR 'fromjson? | select(.audit and .tenantId == "acme" and .auditOutcome == "denied")'

# Everything about one request: the correlationId from an error response or X-Correlation-Id header
kubectl -n identity-provider logs deploy/identity-provider | jq -cR 'fromjson? | select(.correlationId == "<id>")'
```

`-R` with `fromjson?` skips lines that aren't JSON: the JVM prints
`Picked up JAVA_TOOL_OPTIONS: …` before logging starts, and plain `jq` would stop
at that first line.

Fields: `auditAction`, `auditOutcome` (`success` / `denied` / `failure`),
`httpStatus`, `actorType` and `actor`, `tenantId`, `resource`, `correlationId`.
Audit lines never contain passwords, client secrets, or tokens.

The node keeps only recent log files, and they disappear with the pod. With
the monitoring stack installed (ADR-0018), Alloy ships them to Loki, which
keeps 7 days. In Grafana, Explore → Loki:

```logql
# All audit lines (audit is a label: cheap to select)
{app="identity-provider", audit="true"}

# One tenant, only refusals (tenantId and auditOutcome are fields, parsed with | json)
{app="identity-provider", audit="true"} | json | tenantId="acme" | auditOutcome="denied"

# Everything about one request
{app="identity-provider"} | json | correlationId="<id>"

# Refused tokens per minute, as a graph
sum(count_over_time({app="identity-provider", audit="true"} | json | auditAction="auth.rejected" [1m]))
```

Loki is not an archive: it lives in the cluster it audits. Export anything you
need to keep longer.
