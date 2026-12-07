# ADR-0011: Intra-tenant Resource Server audience scoping

Status: Accepted
Date: 2026-12-07

## Context

Invariant I6 guarantees **cross-tenant** isolation: each tenant has its own OIDC
issuer and signing keys (JWKS), so a Resource Server configured with tenant B's
issuer rejects any JWT issued by tenant A (`EndUserOidcIT`).

However, **within a single tenant**, standard OIDC Resource Server setup
(`JwtDecoders.fromOidcIssuerLocation(issuer)`) only validates the signature,
issuer (`iss`), and expiry (`exp`/`nbf`). Because the v1 Tenant API manages
clients, users, and roles without exposing custom OAuth2 resource / audience
definitions (Keycloak audience protocol mappers), a valid access token issued to
*any* client of tenant A (for example, `reports-worker` or `acme-spa`) passes
pure issuer-and-signature validation on *every* Resource Server of tenant A.

We need an explicit v1 stance so tenant developers know how to scope access
between multiple APIs inside the same tenant without silently over-trusting
every tenant token.

## Decision

1. **No custom audience/API resource endpoint in v1.**
   The v1 Tenant Management API stays focused on tenants, OIDC clients, users,
   and roles. Exposing Keycloak's audience protocol-mapper machinery in v1 would
   add API surface before multi-API tenant requirements are settled.
2. **Resource Servers enforce intra-tenant boundaries via `azp` and roles.**
   When a tenant runs multiple independent Resource Servers that must not accept
   tokens minted for unrelated clients of the same tenant, each Resource Server
   MUST combine standard issuer validation with:
   - **`azp` (Authorized Party) allowlist:** validate that the `azp` claim
     matches the expected calling client ID(s) (for example, using Spring
     Security's `DelegatingOAuth2TokenValidator` with
     `JwtValidators.createDefaultWithIssuer(issuer)` and a `JwtClaimValidator`
     on `azp`).
   - **Tenant roles (`realm_access.roles`):** enforce operation-level
     authorization using roles managed through `/v1/tenants/{tenantId}/roles`.
3. **Clear upgrade path to standard `aud` claims.**
   If a future release introduces multi-API audience scoping (e.g.
   `/v1/tenants/{tenantId}/apis` or an `audiences` attribute on clients backed
   by Keycloak audience mappers), Resource Servers can switch from `azp`
   allowlists to `aud` checks without breaking existing v1 clients.

## Verification

- `EndUserOidcIT#resourceServerCanRestrictIntraTenantCallersByAzp` provisions
  two `SERVICE_M2M` clients in `tenant-a` (`billing-worker` and
  `reports-worker`) and proves that a Resource Server configured with
  `JwtValidators.createDefaultWithIssuer(issuer)` + an `azp` validator for
  `billing-worker` accepts `billing-worker`'s token and rejects
  `reports-worker`'s token with `JwtValidationException`.

## Consequences

**Good:**
- Keeps the v1 Tenant API small, engine-agnostic, and free of premature
  audience/scope abstractions.
- Gives tenant teams a concrete, tested pattern (same Spring Security
  `OAuth2TokenValidator` primitive already used by the facade itself in
  ADR-0006).

**Bad / costs:**
- Resource Servers in multi-API tenants must maintain an explicit allowlist of
  authorized client IDs (`azp`) rather than checking a single logical `aud`
  name until a future API-audience feature is added.
- In v1, M2M (`SERVICE_M2M`) clients cannot hold tenant roles — roles can only
  be assigned to tenant users and service-account users are hidden (ADR-0007,
  ADR-0008). For machine callers, the `azp` allowlist is therefore the *only*
  intra-tenant access control.
