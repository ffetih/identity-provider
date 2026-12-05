# ADR-0004: Store v1 tenant metadata in Keycloak realm attributes

Status: Accepted
Date: 2026-12-03

## Context

Phase 2 introduces the Operator API (`/v1/operator/tenants/**`), which must
onboard, list, inspect, suspend, and reactivate tenants (plan §5.1). For each
tenant, v1 needs a small set of metadata: `tenantId`, `displayName`, `status`
(`ACTIVE` or `SUSPENDED`), `createdAt`, and `issuer`. Plan §3.3 scopes v1 to
tens of operator-onboarded B2B tenants, and plan §5.3 leaves billing, quotas,
and persistent audit history out of v1. Plan §7 leaves open whether this
metadata should live in Keycloak realm attributes or in a small database owned
by the facade.

## Decision

In v1, **Keycloak is the sole source of truth** for tenant metadata; the facade
does not own a database.

- **Status lives only in `enabled`:** a tenant's status is derived strictly from
  its Keycloak realm's `enabled` flag (`ACTIVE` when `true`, `SUSPENDED` when
  `false`). No separate status attribute is stored, so status cannot drift.
  Suspending a tenant (`enabled=false`) is expected to make Keycloak refuse
  end-user sign-in and token issuance — including for the tenant's management
  client — enforcing invariant **I9** directly inside Keycloak rather than in
  facade code. This is verified by the suspend issue's integration test (I9).
- **Managed marker (defense in depth):** onboarding sets realm attribute
  `identity-provider.tenant=true`. Listing tenants filters on this marker even
  though Keycloak already limits which realms the service account can see.
- **Namespaced metadata attributes:** extra v1 fields live in `identity-provider.*`
  realm attributes, starting with `identity-provider.created-at` (ISO-8601 UTC).
  `displayName` uses the native realm `displayName` field, and `issuer` is
  derived from `KC_HOSTNAME` + `/realms/{tenantId}`.

| Tenant field | Storage in Keycloak |
| --- | --- |
| `tenantId` | Realm name (`realm`, immutable slug) |
| `displayName` | Realm `displayName` |
| `status` | Derived from realm `enabled` (`true` = `ACTIVE`, `false` = `SUSPENDED`) |
| Managed marker | Realm attribute `identity-provider.tenant` = `"true"` |
| `createdAt` | Realm attribute `identity-provider.created-at` (ISO-8601 UTC) |
| `issuer` | Derived from `KC_HOSTNAME` + `/realms/{tenantId}` (not stored) |

**Experimental evidence (Keycloak 26.8.2):**

- **#23** (`KeycloakAdminApiIT.cachedTokenCanAdministerNewlyCreatedRealmWithoutRefresh`)
  verified that a single cached `client_credentials` token that creates a realm
  can immediately administer that realm without forcing a token refresh.
- **#27** (`KeycloakAdminApiIT.serviceAccountListsOnlyRealmsItCreatedIncludingDisabledAndAttributes`)
  verified that `GET /admin/realms` using the least-privilege `create-realm`
  service account returns only realms created by that account (excluding `master`
  and bootstrap-created realms such as `platform`), still returns disabled
  (`enabled=false`) realms, and includes custom `attributes` directly in the
  list response (avoiding N+1 fetches).

The `TenantStore` interface lives in the tenant domain package; its
implementation (`KeycloakTenantStore`) lives in the `keycloak` package. REST
and service code depend only on the interface, never on Keycloak realm
attributes directly.

## Alternatives considered

1. **Facade-owned PostgreSQL table (Option B):**
   Provides typed columns, SQL filtering and paging, change history, and room
   for billing and quotas.
   - *Why rejected for v1:* introduces the **dual-write problem** immediately —
     onboarding, suspend, and activate must update both Keycloak and PostgreSQL
     without a distributed transaction. Avoiding drift requires a provisioning
     state machine (`PENDING → ACTIVE`) and a reconciliation job, plus
     JDBC/Flyway, extra SOPS credentials, and another Testcontainer, all for a
     handful of fields across tens of tenants.
2. **Hybrid (facade database as a cache / read model):**
   Keeps Keycloak as source of truth while caching reads in PostgreSQL, but
   still requires cache invalidation or event ingestion (Keycloak admin events
   or polling), which is unnecessary operational complexity at v1 scale.
3. **Query Keycloak's PostgreSQL database directly:**
   Couples the facade to Keycloak's undocumented internal schema and breaks
   across Keycloak upgrades.

## Consequences

**Good:**

- Single source of truth: no dual-write drift between a facade database and
  Keycloak.
- Invariant **I9** (suspended tenants cannot sign in or obtain new tokens) is
  enforced natively by Keycloak via `enabled=false` (verified in the suspend
  integration test).
- The Spring Boot facade remains stateless (plan §5.3) with minimal
  infrastructure in Compose, CI, and Kubernetes.
- Single-call tenant listing (`GET /admin/realms`) with natural least-privilege
  isolation and `identity-provider.tenant=true` defense in depth.

**Bad / costs:**

- Access tokens issued before suspension stay valid until they expire, so
  access-token lifetime is kept short (plan §4.2).
- Weak querying: no server-side filtering, sorting, or pagination beyond listing
  realms in memory (fine for tens of tenants in v1, not hundreds or thousands).
- No change or audit history in storage, and attributes are untyped strings.
- Data is stored in a Keycloak-specific shape, and read endpoints depend on
  Keycloak Admin API availability.
- Multi-step onboarding within Keycloak (creating the realm, then its
  management client and policies) can still partially fail and must be
  cleanly handled or retryable.

**When to revisit:** introduce a facade-owned database when **billing, quotas,
persistent audit history, hundreds+ tenants, or a second identity engine** are
needed. When that happens, feed the database *from* Keycloak (admin events or
an outbox) so Keycloak stays the source of truth rather than adding naive
dual-writes.

## Updates

- 2026-12-05: The facade does not read `KC_HOSTNAME` itself. It builds the
  issuer from the `identity-provider.issuer-base-url` property, which must be
  set to the same public URL as `KC_HOSTNAME` (`<issuer-base-url>/realms/{tenantId}`).
