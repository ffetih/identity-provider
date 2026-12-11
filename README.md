# identity-provider

[![CI](https://github.com/ffetih/identity-provider/actions/workflows/ci.yml/badge.svg)](https://github.com/ffetih/identity-provider/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/ffetih/identity-provider)](https://github.com/ffetih/identity-provider/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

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
| **Phase 6** | Observability (Prometheus, Grafana, Loki) & documentation site | 🔜 Next |

## Documentation

- **Plan & Invariants:** [docs/modules/project/pages/plan.adoc](docs/modules/project/pages/plan.adoc)
- **Architecture Decisions:** [ADR-0001](docs/modules/architecture/pages/0001-management-plane-and-oidc-plane.adoc) · [ADR-0002](docs/modules/architecture/pages/0002-bootstrap-keycloak-with-java-command.adoc) · [ADR-0003](docs/modules/architecture/pages/0003-operator-authentication.adoc) · [ADR-0004](docs/modules/architecture/pages/0004-tenant-metadata-in-keycloak-realm-attributes.adoc) · [ADR-0005](docs/modules/architecture/pages/0005-resumable-tenant-onboarding.adoc) · [ADR-0006](docs/modules/architecture/pages/0006-tenant-api-authentication-and-isolation.adoc) · [ADR-0007](docs/modules/architecture/pages/0007-tenant-users.adoc) · [ADR-0008](docs/modules/architecture/pages/0008-tenant-roles.adoc) · [ADR-0009](docs/modules/architecture/pages/0009-identity-engine-failures.adoc) · [ADR-0010](docs/modules/architecture/pages/0010-login-theme.adoc) · [ADR-0011](docs/modules/architecture/pages/0011-intra-tenant-resource-server-audience.adoc) · [ADR-0012](docs/modules/architecture/pages/0012-kubernetes-deployment.adoc) · [ADR-0013](docs/modules/architecture/pages/0013-ingress-allowlist.adoc) · [ADR-0014](docs/modules/architecture/pages/0014-in-cluster-isolation.adoc) · [ADR-0015](docs/modules/architecture/pages/0015-sops-and-argocd-gitops.adoc) · [ADR-0016](docs/modules/architecture/pages/0016-structured-and-audit-logging.adoc) · [ADR-0017](docs/modules/architecture/pages/0017-metrics-and-management-port.adoc) · [ADR-0018](docs/modules/architecture/pages/0018-monitoring-stack.adoc) · [ADR-0019](docs/modules/architecture/pages/0019-tracing.adoc) · [ADR-0020](docs/modules/architecture/pages/0020-opensearch-profile.adoc)
- **Verification Matrix & Testing:** [docs/modules/reference/pages/testing.adoc](docs/modules/reference/pages/testing.adoc)
- **Keycloak 26.8.2 Behaviour Characterization:** [docs/modules/reference/pages/keycloak-behaviour.adoc](docs/modules/reference/pages/keycloak-behaviour.adoc)
- **Operator Runbook:** [docs/modules/operations/pages/operator-runbook.adoc](docs/modules/operations/pages/operator-runbook.adoc) — includes the k3d operator door, reading the audit log, and the alerts
- **Recovery and Rotation Runbook:** [docs/modules/operations/pages/recovery-runbook.adoc](docs/modules/operations/pages/recovery-runbook.adoc) — break-glass temporary admin, the operator's password, the service-account secret, Grafana's admin, a lost `age` key
- **Kubernetes Deployment:** [deploy/README.md](deploy/README.md) — k3d, Argo CD, SOPS, and the Ingress / NetworkPolicy checks
- **Daily Access (cheat sheet):** [docs/modules/operations/pages/daily-access.adoc](docs/modules/operations/pages/daily-access.adoc) — port-forwards, passwords to the clipboard, tokens, deploy checks, trace and log queries on the local cluster
- **Tenant API Guide:** [docs/modules/reference/pages/tenant-api-guide.adoc](docs/modules/reference/pages/tenant-api-guide.adoc) — token, clients, users, roles, errors, sign-in
- **API Contracts:** [Operator API](docs/api/operator-api.yaml) · [Tenant API](docs/api/tenant-api.yaml)
- **Developer Book (AsciiDoc):** [docs/developer-book/](docs/developer-book/)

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
[ADR-0002](docs/modules/architecture/pages/0002-bootstrap-keycloak-with-java-command.adoc)): it configures
`identity-provider-admin` in `master`, creates the `platform` realm and operator
account, verifies the service account, and deletes the temporary bootstrap admin.

`source .env` sets `IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET`, and bootstrap
reuses the same value; if you change it later, run bootstrap again to update the
client.

```bash
./mvnw package -DskipTests
set -a && source .env && set +a
java -jar target/identity-provider-0.1.0-SNAPSHOT.jar --spring.profiles.active=bootstrap
```

Re-running the command after a successful bootstrap logs that Keycloak is already
bootstrapped and exits with status `0`. Note that "already bootstrapped" means
the service account can obtain a token; the command cannot inspect `master`,
because the service account is deliberately denied access to `master`.

For the operator's first sign-in, open
`http://localhost:8180/realms/platform/account` and log in with
`BOOTSTRAP_OPERATOR_USERNAME` and `BOOTSTRAP_OPERATOR_TEMPORARY_PASSWORD` —
Keycloak will require setting a new password immediately.

## Container images

CI builds two images on every pull request and publishes them to GHCR from
`main` and release tags ([ADR-0012](docs/modules/architecture/pages/0012-kubernetes-deployment.adoc)):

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
  live cluster.

## Code formatting

Java code is formatted with [Palantir Java Format](https://github.com/palantir/palantir-java-format)
via Spotless. `./mvnw validate` checks formatting before compilation.

- Format from the command line: `./mvnw spotless:apply`
- In IntelliJ IDEA: install the **palantir-java-format** plugin and enable *Settings → Tools → Actions on Save → Reformat code*
