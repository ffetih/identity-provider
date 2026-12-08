# Operator Runbook

Step-by-step commands to start the facade locally, sign in as an operator using
the Device Authorization Grant (`operator-cli`), and manage tenants through the
Operator API (`/v1/operator/**`).

Lost access, or a platform secret to rotate (the operator's password, the
facade's service-account secret, Grafana's admin, the `age` key): see the
[Recovery and Rotation Runbook](recovery-runbook.md).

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

## Alerts

The alert rules live in `deploy/monitoring/base/alerts.yaml` (ADR-0018 §7). Each
alert links to its section below. Firing alerts show in Prometheus
(`http://localhost:9090/alerts`) and Alertmanager; no notification channel is
configured locally. The `identity-provider` dashboard in Grafana has a panel
for each of them.

Open the doors first (operator access, like Argo CD):

```bash
kubectl -n monitoring port-forward svc/kube-prometheus-stack-grafana 3000:80 &
kubectl -n monitoring port-forward svc/kube-prometheus-stack-prometheus 9090:9090 &
```

### IdentityProviderDown

**Means:** Prometheus can't scrape the facade's management port for 2 minutes.
Tenants get errors or no answer at all.

**First look:**

```bash
kubectl -n identity-provider get pods -l app=identity-provider
kubectl -n identity-provider describe pod -l app=identity-provider | tail -20   # events: probes, OOMKilled, image pull
kubectl -n identity-provider logs deploy/identity-provider --previous | tail -50
```

**Likely causes:** the pod crash-loops (bad config or secret, OOMKilled), a
new image can't be pulled, or the pod runs but Prometheus can't reach port
9000 (a NetworkPolicy change: run `deploy/verify-networkpolicies.sh`).

### KeycloakDown

**Means:** Keycloak's management port doesn't answer. Sign-ins fail, and the
facade answers `503` for every call that needs the engine.

**First look:**

```bash
kubectl -n identity-provider get pods -l app=keycloak
kubectl -n identity-provider logs deploy/keycloak | tail -50
kubectl -n identity-provider get pods -l app=postgres    # Keycloak can't start without its database
```

**Likely causes:** Postgres is down or its password changed, Keycloak ran out
of memory, or a start-up option is wrong after an image bump.

### IdentityEngineFailing

**Means:** more than 10 % of the facade's calls to Keycloak end in `5xx` or get
no answer (connect or read timeout). API callers see `502` or `503` (ADR-0009).

**First look:** dashboard row "Identity engine", panel "Keycloak calls by
outcome": `UNKNOWN` means no answer (network, timeouts), `SERVER_ERROR` means
Keycloak answered `5xx`. Then:

```logql
{app="identity-provider", level=~"WARN|ERROR"}
```

**Likely causes:** Keycloak is overloaded or restarting (see KeycloakDown),
Postgres is slow, or a NetworkPolicy blocks facade → Keycloak 8080.

### IdentityProviderHighErrorRate

**Means:** more than 5 % of API answers are `5xx`, with real traffic (at least
6 requests a minute).

**First look:** dashboard row "API", panel "Answers by status". `503` points
to the engine (IdentityEngineFailing); `500` is a bug in the facade:

```logql
{app="identity-provider", level="ERROR"}
```

Every error response carries a `correlationId`; follow one request with
`{app="identity-provider"} | json | correlationId="<id>"`.

### IdentityProviderSlowResponses

**Means:** fewer than 90 % of API requests finish within 1 s over 10 minutes.

**First look:** dashboard panels "p95 duration by route" and "p95 Keycloak
call duration by route". If the Keycloak calls are slow too, the engine is the
cause; if only one route is slow, look at that operation (realm creation during
onboarding is slow by nature and takes seconds).

### IdentityProviderAuthRejectedBurst

**Means:** more than 20 presented tokens were rejected in 5 minutes: expired,
forged, or issued for another tenant (ADR-0016).

**First look:**

```logql
{app="identity-provider", audit="true"} | json | auditAction="auth.rejected"
```

Group by `tenantId` and `resource`. One tenant and one path: that tenant's app
probably uses an expired or wrong token (contact the tenant). Many tenants or
random paths: someone is guessing. The caller's address is not in the facade's
log; Traefik's access log (off by default in k3s) would show it.

### IdentityProviderAccessDeniedBurst

**Means:** more than 20 requests with a valid token were refused in 5 minutes:
a missing role, or a suspended tenant (`access.denied.tenant-suspended`).

**First look:**

```logql
{app="identity-provider", audit="true"} | json | auditAction=~"access.denied.*"
```

A suspended tenant whose apps keep calling is expected and harmless; tell the
tenant. Denials for a missing role usually mean a client lost its
`tenant_management` role, or a client tries paths it isn't meant to.

### IdentityProviderMemoryNearLimit

**Means:** the facade's container uses more than 90 % of its memory limit for
10 minutes. At the limit the kernel kills it (`OOMKilled`).

**First look:** dashboard row "Runtime": is the heap growing steadily (a leak)
or does the working set sit just above heap max (metaspace, threads, buffers)?
The JVM takes 75 % of the limit for heap (`-XX:MaxRAMPercentage=75`). Raise
`resources.limits.memory` in `deploy/base/identity-provider.yaml` if the load
is real.
