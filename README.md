# identity-provider

[![CI](https://github.com/ffetih/identity-provider/actions/workflows/ci.yml/badge.svg)](https://github.com/ffetih/identity-provider/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/ffetih/identity-provider)](https://github.com/ffetih/identity-provider/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Docs](https://img.shields.io/badge/docs-site-c45c26)](https://ffetih.github.io/identity-provider/)

A central, isolated, multi-tenant B2B identity provider facade built with **Java 25**, **Spring Boot 4.2**, and **Keycloak 26**. Companies rent isolated identity spaces for their own applications through an engine-agnostic REST API — never seeing Keycloak, its realms, or its admin credentials.

## Architecture

```mermaid
flowchart LR
    Op["Operator CLI<br/>(Device Flow)"] -->|"Bearer JWT (platform)"| OpAPI["Operator API<br/>/v1/operator/**"]
    TB["Tenant Backend<br/>(M2M Client)"] -->|"Bearer JWT (tenant)"| TenAPI["Tenant API<br/>/v1/tenants/{id}/**"]
    User["End User Browser"] -->|"OIDC + PKCE"| OIDC["Keycloak OIDC<br/>/realms/{id}/..."]

    subgraph Facade["identity-provider (Spring Boot 4 / Java 25)"]
        OpAPI
        TenAPI
    end

    Facade -->|"Least-privilege Admin API<br/>(create-realm only)"| KC["Keycloak 26<br/>(Internal)"]
    OIDC --- KC
    KC --> PG[("PostgreSQL 17")]
```

## Status by Phase

| Phase | Scope | Status |
|---|---|---|
| **Phase 1** | Foundation, Docker Compose, idempotent Java `bootstrap` profile | ✅ Done ([`v0.1.0`](https://github.com/ffetih/identity-provider/releases/tag/v0.1.0)) |
| **Phase 2** | Operator API (resumable onboard, list, inspect, suspend/activate, rotate), I9/I10/I11 tests, runbook | ✅ Done ([`v0.2.0`](https://github.com/ffetih/identity-provider/releases/tag/v0.2.0)) |
| **Phase 3** | Tenant Management API (`/v1/tenants/{id}/...`), strict cross-tenant isolation, Users/Roles/Clients CRUD, ADR-0006..0009 | ✅ Done ([`v0.3.0`](https://github.com/ffetih/identity-provider/releases/tag/v0.3.0)) |
| **Phase 4** | End-user OIDC verification (PKCE login, JWKS validation, custom login theme, I6, ADR-0010..0011) | ✅ Done ([`v0.4.0`](https://github.com/ffetih/identity-provider/releases/tag/v0.4.0)) |
| **Phase 5** | Kubernetes (k3d), GitOps (Argo CD), SOPS secrets, Ingress allowlist (I1–I3), NetworkPolicies, structured and audit logging, ADR-0012..0016 | ✅ Done ([`v0.5.0`](https://github.com/ffetih/identity-provider/releases/tag/v0.5.0)) |
| **Phase 6** | Observability (metrics, logs, alerts, runbooks, traces, a second profile with OpenSearch and Jaeger) & the documentation site, ADR-0017..0020 | 🚧 In progress (drills and close-out left) |

## Documentation

**Documentation site: <https://ffetih.github.io/identity-provider/>**, built from `docs/` and published from `main` by CI.

- **Developer Book:** [How to use this book](https://ffetih.github.io/identity-provider/developer-book/00-how-to-use-this-book.html) — a conversational tour, from the two planes to the code layout
- **How the deployment works:** [deploy/, manifest by manifest](https://ffetih.github.io/identity-provider/platform/index.html) · setup steps in [deploy/README.md](deploy/README.md) (k3d, Argo CD, SOPS, the Ingress and NetworkPolicy checks)
- **Plan & Invariants:** [Architecture and v1 plan](https://ffetih.github.io/identity-provider/project/plan.html)
- **Architecture Decisions:** [all twenty](https://ffetih.github.io/identity-provider/architecture/index.html) · [ADR-0001](https://ffetih.github.io/identity-provider/architecture/0001-management-plane-and-oidc-plane.html) · [ADR-0002](https://ffetih.github.io/identity-provider/architecture/0002-bootstrap-keycloak-with-java-command.html) · [ADR-0003](https://ffetih.github.io/identity-provider/architecture/0003-operator-authentication.html) · [ADR-0004](https://ffetih.github.io/identity-provider/architecture/0004-tenant-metadata-in-keycloak-realm-attributes.html) · [ADR-0005](https://ffetih.github.io/identity-provider/architecture/0005-resumable-tenant-onboarding.html) · [ADR-0006](https://ffetih.github.io/identity-provider/architecture/0006-tenant-api-authentication-and-isolation.html) · [ADR-0007](https://ffetih.github.io/identity-provider/architecture/0007-tenant-users.html) · [ADR-0008](https://ffetih.github.io/identity-provider/architecture/0008-tenant-roles.html) · [ADR-0009](https://ffetih.github.io/identity-provider/architecture/0009-identity-engine-failures.html) · [ADR-0010](https://ffetih.github.io/identity-provider/architecture/0010-login-theme.html) · [ADR-0011](https://ffetih.github.io/identity-provider/architecture/0011-intra-tenant-resource-server-audience.html) · [ADR-0012](https://ffetih.github.io/identity-provider/architecture/0012-kubernetes-deployment.html) · [ADR-0013](https://ffetih.github.io/identity-provider/architecture/0013-ingress-allowlist.html) · [ADR-0014](https://ffetih.github.io/identity-provider/architecture/0014-in-cluster-isolation.html) · [ADR-0015](https://ffetih.github.io/identity-provider/architecture/0015-sops-and-argocd-gitops.html) · [ADR-0016](https://ffetih.github.io/identity-provider/architecture/0016-structured-and-audit-logging.html) · [ADR-0017](https://ffetih.github.io/identity-provider/architecture/0017-metrics-and-management-port.html) · [ADR-0018](https://ffetih.github.io/identity-provider/architecture/0018-monitoring-stack.html) · [ADR-0019](https://ffetih.github.io/identity-provider/architecture/0019-tracing.html) · [ADR-0020](https://ffetih.github.io/identity-provider/architecture/0020-opensearch-profile.html)
- **Verification Matrix & Testing:** [Testing](https://ffetih.github.io/identity-provider/reference/testing.html)
- **Keycloak 26.8.2 Behaviour Characterization:** [Keycloak behaviour we rely on](https://ffetih.github.io/identity-provider/reference/keycloak-behaviour.html)
- **Operator Runbook:** [Operator Runbook](https://ffetih.github.io/identity-provider/operations/operator-runbook.html) — includes the k3d operator door, reading the audit log, and the alerts
- **Recovery and Rotation Runbook:** [Recovery and Rotation Runbook](https://ffetih.github.io/identity-provider/operations/recovery-runbook.html) — break-glass temporary admin, the operator's password, the service-account secret, Grafana's admin, a lost `age` key
- **Daily Access (cheat sheet):** [Daily Access](https://ffetih.github.io/identity-provider/operations/daily-access.html) — port-forwards, passwords to the clipboard, tokens, deploy checks, trace and log queries on the local cluster
- **Drills:** [D1: profile round trip](https://ffetih.github.io/identity-provider/operations/drill-d1-profile-round-trip.html) · [D2: follow a refused request](https://ffetih.github.io/identity-provider/operations/drill-d2-refused-request.html) — runbooks practised on the live cluster, one screen at a time, with what each step showed
- **Release notes:** [v0.5.0](https://ffetih.github.io/identity-provider/project/release-v0.5.0.html)
- **Tenant API Guide:** [Tenant API Guide](https://ffetih.github.io/identity-provider/reference/tenant-api-guide.html) — token, clients, users, roles, errors, sign-in
- **Example tenant application:** [acme-portal](https://ffetih.github.io/identity-provider/reference/example-tenant-app.html) ([repository](https://github.com/ffetih/acme-portal)) — sign-in in the tenant's realm, roles, an `azp`-checking resource server, the Tenant API behind a page, and what the audit log can and can't tell
- **API Contracts:** [Operator API](docs/api/operator-api.yaml) · [Tenant API](docs/api/tenant-api.yaml)

## Run locally

**Prerequisites:** Docker (with Docker Compose) and Java 25.

1. Create your local environment file and replace the placeholder values (keep `.env` out of Git):
   ```bash
   cp .env.example .env
   ```
   Generate the service-account secret once with `openssl rand -base64 32` and set
   it as `IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET` in `.env`.

2. Start PostgreSQL and Keycloak, then wait until both services report `(healthy)`:
   ```bash
   docker compose up -d
   docker compose ps
   ```

**What you get:** Keycloak 26 running at `http://localhost:8180` (bound to
`127.0.0.1` only), backed by PostgreSQL 17.

**Next:** initialize Keycloak by following [Bootstrapping Keycloak](#bootstrapping-keycloak) below.

To stop the stack:
- `docker compose down` — stops the containers and keeps the PostgreSQL data volume.
- `docker compose down -v` — stops the containers and deletes the PostgreSQL volume (wipes all Keycloak data).

## Bootstrapping Keycloak

The `bootstrap` profile runs a one-shot setup without starting a web server (see
[ADR-0002](https://ffetih.github.io/identity-provider/architecture/0002-bootstrap-keycloak-with-java-command.html)): it configures
`identity-provider-admin` in `master`, creates the `platform` realm and operator
account, verifies the service account, and deletes the temporary bootstrap admin.

`source .env` sets `IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET`, and bootstrap
reuses the same value; if you change it later, run bootstrap again to update the
client.

```bash
./mvnw package -DskipTests
set -a && source .env && set +a
java -jar target/identity-provider-*.jar --spring.profiles.active=bootstrap
```

Re-running the command after a successful bootstrap logs that Keycloak is already
bootstrapped and exits with status `0`. Note that "already bootstrapped" means
the service account can obtain a token; the command cannot inspect `master`,
because the service account is deliberately denied access to `master`.

For the operator's first sign-in, open
`http://localhost:8180/realms/platform/account` and log in with
`BOOTSTRAP_OPERATOR_USERNAME` and `BOOTSTRAP_OPERATOR_TEMPORARY_PASSWORD` —
Keycloak will require setting a new password immediately.

Then start the facade itself (or run it from your IDE, with the same environment):

```bash
set -a && source .env && set +a
java -jar target/identity-provider-*.jar
curl -fsS http://localhost:9000/actuator/health   # health and metrics live on port 9000
```

The APIs listen on `http://localhost:8080`; the [Operator Runbook](https://ffetih.github.io/identity-provider/operations/operator-runbook.html)
walks through signing in as an operator and onboarding the first tenant.

## Container images

CI builds two images on every pull request and publishes them to GHCR from
`main` and release tags ([ADR-0012](https://ffetih.github.io/identity-provider/architecture/0012-kubernetes-deployment.html)):

- `ghcr.io/ffetih/identity-provider`: the facade (`Dockerfile`)
- `ghcr.io/ffetih/identity-provider-keycloak`: Keycloak with the login theme (`docker/keycloak/Dockerfile`)

Build them locally from the repository root:

```bash
./mvnw -B package -DskipTests      # the facade image packages target/identity-provider-*.jar
docker build -t identity-provider:dev .
docker build -t identity-provider-keycloak:dev -f docker/keycloak/Dockerfile .
```

## Run on Kubernetes

The same stack runs on a local k3d cluster, delivered by Argo CD from `main`
([deploy/README.md](deploy/README.md)):

```mermaid
flowchart LR
    Git["GitHub main<br/>deploy/overlays/local"] -->|"watches"| Argo["Argo CD<br/>+ KSOPS (age key)"]
    Argo -->|"syncs, decrypts secret.enc.yaml,<br/>runs PostSync bootstrap"| NS["namespace identity-provider<br/>Postgres · Keycloak · facade"]
    Browser["Browser / tenant app"] -->|"id.localtest.me:8080"| Traefik["Traefik<br/>Ingress allowlist (I1–I3)"]
    Traefik --> NS
    Operator["Operator"] -->|"kubectl port-forward"| NS
```

- **Two doors** (ADR-0013): tenants and end users come in through the Ingress allowlist; the
  operator plane (`platform` realm, `/v1/operator/**`) is reachable only by `kubectl port-forward`.
- **Inner wall** (ADR-0014): NetworkPolicies allow only the connections the system needs.
- **Secrets in Git, encrypted** (ADR-0015): SOPS + age, decrypted inside Argo CD by KSOPS.
- **Logs** (ADR-0016): JSON in the cluster, a correlation id per request, and an audit line for
  every state change or refused request.
- **Metrics** (ADR-0017): health and Prometheus metrics on a separate management port (9000),
  open only to Prometheus in the `monitoring` namespace.
- **Monitoring stack** (ADR-0018): Prometheus, Grafana, Loki and Alloy from their Helm charts as
  Argo CD Applications; the audit log is queryable in Grafana. Traces go to one address, `otlp`,
  stored by Tempo (ADR-0019). A second profile swaps logs and traces for Fluent Bit, OpenSearch
  and Jaeger by one line in Git (ADR-0020).
- **Proof:** `deploy/verify-ingress.sh` and `deploy/verify-networkpolicies.sh` check the walls on a
  live cluster; the [drills](https://ffetih.github.io/identity-provider/operations/drill-d2-refused-request.html) practise the runbooks on it.

## Build and test

```bash
./mvnw verify                 # unit tests, integration tests against a real Keycloak (Testcontainers: needs Docker), coverage
npm ci && npm run docs:check && npm run docs   # the documentation site, into build/site
```

Each test names the invariant or ADR it proves; the [verification matrix](https://ffetih.github.io/identity-provider/reference/testing.html)
lists them. The coverage report is `target/site/jacoco/index.html`.

## Code formatting

Java code is formatted with [Palantir Java Format](https://github.com/palantir/palantir-java-format)
via Spotless. `./mvnw validate` checks formatting before compilation.

- Format from the command line: `./mvnw spotless:apply`
- In IntelliJ IDEA: install the **palantir-java-format** plugin and enable *Settings → Tools → Actions on Save → Reformat code*
