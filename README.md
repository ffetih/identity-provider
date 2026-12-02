# identity-provider

A central, isolated, multi-tenant identity provider. Companies rent it as the
IAM provider for their own applications.

Tenants work only through its public APIs. They never see the Keycloak behind
it or its admin credentials.

Status: early development. Plan: [docs/plan.md](docs/plan.md)
