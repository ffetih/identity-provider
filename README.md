# identity-provider

A central, isolated, multi-tenant identity provider. Companies rent it as the
IAM provider for their own applications.

Tenants work only through its public APIs. They never see the Keycloak behind
it or its admin credentials.

Status: early development. Plan: [docs/plan.md](docs/plan.md)

## Code formatting

Java code is formatted with [Palantir Java Format](https://github.com/palantir/palantir-java-format)
via Spotless. `./mvnw validate` checks formatting before compilation.

- Format from the command line: `./mvnw spotless:apply`
- In IntelliJ IDEA: install the **palantir-java-format** plugin and enable *Settings → Tools → Actions on Save → Reformat code*

## Bootstrapping Keycloak

The `bootstrap` profile runs a one-shot setup without starting a web server (see
[ADR-0002](docs/adr/0002-bootstrap-keycloak-with-java-command.md)): it configures
`identity-provider-admin` in `master`, creates the `platform` realm and operator
account, verifies the service account, and deletes the temporary bootstrap admin.

Generate the service-account secret once (`openssl rand -base64 32`) and store it
in `.env` as `BOOTSTRAP_SERVICE_ACCOUNT_SECRET`. The facade will use the same
secret; if you change it later, run bootstrap again to update the client.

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
