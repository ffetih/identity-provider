# identity-provider

A central, isolated, multi-tenant identity provider. Companies rent it as the
IAM provider for their own applications.

Tenants work only through its public APIs. They never see the Keycloak behind
it or its admin credentials.

Status: early development. Plan: [docs/plan.md](docs/plan.md) · Operator runbook: [docs/operator-runbook.md](docs/operator-runbook.md)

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
[ADR-0002](docs/adr/0002-bootstrap-keycloak-with-java-command.md)): it configures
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

## Code formatting

Java code is formatted with [Palantir Java Format](https://github.com/palantir/palantir-java-format)
via Spotless. `./mvnw validate` checks formatting before compilation.

- Format from the command line: `./mvnw spotless:apply`
- In IntelliJ IDEA: install the **palantir-java-format** plugin and enable *Settings → Tools → Actions on Save → Reformat code*
