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
