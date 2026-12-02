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

```bash
./mvnw package -DskipTests
set -a && source .env && set +a
java -jar target/identity-provider-0.1.0-SNAPSHOT.jar --spring.profiles.active=bootstrap
```

Re-running the command after a successful bootstrap logs that Keycloak is already
bootstrapped and exits with status `0`.
