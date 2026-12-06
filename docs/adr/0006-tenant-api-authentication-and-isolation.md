# ADR-0006: Tenant API authentication, cross-tenant isolation, and I9 enforcement

Status: Accepted
Date: 2026-12-06

## Context

Phase 3 introduces the Tenant Management API (`/v1/tenants/{tenantId}/**`, plan
§5.2), called by each tenant's backend using its confidential `tenant-management`
service-account client. Unlike the Operator API (ADR-0003), which validates tokens
against a single static `platform` realm, the Tenant API serves an open-ended set
of onboarded tenants and must enforce four security invariants:

- **I5 (cross-tenant isolation):** a token issued for Tenant A must never access
  Tenant B's endpoints.
- **I6 (end-user tokens refused):** an end-user access token from Tenant A must
  never access Tenant A's management API.
- **I7 (plane separation):** an operator token (`platform`) or `master` token
  must never access the Tenant API.
- **I9 (suspended tenant refused everywhere):** ADR-0004 notes that disabling a
  tenant's realm stops new token issuance immediately, but access tokens already
  issued remain cryptographically valid for up to 300 s. Signature validation
  alone is not enough to enforce I9 on the Tenant API.

Plan §7 also leaves open what HTTP status the Tenant API should return for a
tenant that does not exist (`404` vs `403` vs `401`), to avoid revealing tenant
names.

## Decision

### 1. Dedicated `SecurityFilterChain` for `/v1/tenants/**`

Add a second ordered `SecurityFilterChain` (`@Order(2)`) matching
`/v1/tenants/**`, sitting between the Operator chain (`@Order(1)`,
`/v1/operator/**`) and the fallback deny-all chain (`@Order(3)`, denying
everything except `/actuator/health`):

- Stateless (`SessionCreationPolicy.STATELESS`), CSRF disabled.
- Reuses `ProblemDetailSecurityHandlers` so 401 and 403 responses are RFC 9457
  `ProblemDetail` payloads with `WWW-Authenticate` headers and no engine terms
  (I11).

### 2. Path-bound per-tenant JWT verification (I5, I6, I7)

The facade **never** uses an unverified `iss` claim from the incoming JWT to
choose a `JwtDecoder` or JWKS URL. Instead, the `{tenantId}` path segment drives
authentication:

1. Parse `{tenantId}` through `TenantId`. Any invalid slug or reserved platform
   name (`master`, `platform`, `admin`, `system`) is rejected with `401
   Unauthorized` before touching Keycloak or allocating a decoder.
2. Look up the tenant via `TenantStore.find(tenantId)`.
   - If the tenant does not exist, or is in `PROVISIONING` (activation gate
     closed, ADR-0005), reject with **`401 Unauthorized`**. No `JwtDecoder` is
     created and no JWKS request is made, which prevents both unbounded decoder
     cache growth and tenant-name enumeration.
3. For a `READY` tenant (`ACTIVE` or `SUSPENDED`), resolve a per-tenant
   `JwtDecoder` cached by `tenantId` (backed by Keycloak's internal JWKS URI
   `{identity-provider.keycloak.base-url}/realms/{tenantId}/protocol/openid-connect/certs`)
   and validate:
   - RS256 signature against that tenant's JWKS;
   - `exp` / `nbf` timestamps;
   - `iss` equals `{identity-provider.issuer-base-url}/realms/{tenantId}`
     (exact match against the path tenant — blocks cross-tenant, `platform`, and
     `master` tokens);
   - `aud` contains `identity-provider-tenant-api` (blocks end-user tokens, I6);
   - `azp` equals `tenant-management` (defense in depth alongside `aud`, ensuring
     only the facade-provisioned management client can call the Tenant API).

### 3. Immediate I9 enforcement on every Tenant API request

After JWT validation succeeds, enforce `tenant.status() == TenantStatus.ACTIVE`:

- If the tenant is `SUSPENDED`, reject with **`403 Forbidden`** (`ProblemDetail`
  with type `urn:problem:identity-provider:forbidden`, detail `"Tenant is
  suspended."`).
- Checking status *after* JWT verification means an unauthenticated or
  cross-tenant caller still receives `401 Unauthorized` (so suspension status is
  not leaked to unauthorized callers), while the tenant's own management client
  holding a still-valid token receives a clear `403` immediately after
  suspension — eliminating the 300 s window.
- **Keycloak behaviour to pin before implementation:** verify with a
  characterization IT whether a disabled Keycloak realm (`enabled=false`) still
  serves its JWKS endpoint (`/protocol/openid-connect/certs`). If a disabled
  realm refuses JWKS fetches (relevant only after a facade restart with a cold
  JWKS cache), JWT verification fails closed with `401 Unauthorized`, which
  still satisfies I9.

### 4. Status code summary

| Scenario | Status | Reason |
| --- | --- | --- |
| Missing or malformed bearer token | `401 Unauthorized` | Standard OAuth2 Resource Server |
| Invalid or reserved `{tenantId}` in path | `401 Unauthorized` | Rejected before Keycloak/JWKS lookup |
| Unknown tenant (does not exist) | `401 Unauthorized` | Prevents tenant enumeration (resolves plan §7) |
| Tenant in `PROVISIONING` | `401 Unauthorized` | Activation gate closed; no valid token exists |
| Cross-tenant token (Tenant B → Tenant A) | `401 Unauthorized` | Signature and `iss` mismatch (I5) |
| Operator (`platform`) or `master` token | `401 Unauthorized` | `iss` and `aud` mismatch (I7) |
| End-user token from the same tenant | `401 Unauthorized` | Missing `aud` and `azp=tenant-management` (I6) |
| Valid tenant token, tenant is `SUSPENDED` | `403 Forbidden` | Immediate I9 enforcement (or `401` if JWKS cold-fetch fails) |
| Valid tenant token, tenant is `ACTIVE` | Allowed | Scoped strictly to the path `{tenantId}` |

## Alternatives considered

1. **Short-TTL status cache (e.g. 10–30 s) instead of per-request `TenantStore.find`:**
   Reduces Keycloak Admin API calls, but leaves a 10–30 s window after
   suspension where a suspended tenant can still mutate users or clients,
   weakening I9. At v1 scale (tens of tenants, low-frequency management API
   traffic — end-user OIDC traffic goes directly to Keycloak and never hits this
   path), one internal `GET /admin/realms/{tenantId}` per management request is
   acceptable and keeps the facade stateless. A short cache or event-driven
   invalidation can be added later if management traffic grows.
2. **OAuth2 token introspection (`POST .../token/introspect`):**
   Would check both token validity and realm status in one call, but requires
   storing or looking up each tenant's `tenant-management` client secret in the
   facade, violating the single-return secret design (I10) and adding secret
   management complexity.
3. **Return `404 Not Found` for unknown tenants:**
   Allows an unauthenticated or cross-tenant caller to probe `/v1/tenants/{guess}/...`
   and distinguish existing tenants (`401`) from non-existent ones (`404`).
   Returning `401 Unauthorized` for both eliminates that oracle.
4. **Trust the JWT's `iss` claim to select the `JwtDecoder` (`JwtIssuerAuthenticationManagerResolver`):**
   Still requires comparing `iss` against the path `{tenantId}` afterwards, and
   exposes the decoder lookup to untrusted token input. Driving decoder lookup
   from the validated path `{tenantId}` is simpler and keeps the trust boundary
   explicit.

## Consequences

**Good:**

- **Immediate I9 enforcement:** suspending a tenant blocks Tenant API calls
  immediately, closing the 300 s access-token window noted in ADR-0004.
- **No tenant enumeration:** unknown, invalid, reserved, and `PROVISIONING`
  tenants all return `401 Unauthorized` identically to bad tokens.
- **Bounded JWKS cache:** `JwtDecoder` instances are only allocated for existing
  `READY` tenants.
- **Defense in depth:** both `aud=identity-provider-tenant-api` and
  `azp=tenant-management` are required, and controllers receive a validated
  `TenantId` scoped to the authenticated path.

**Bad / costs:**

- Every Tenant API request makes one internal `GET /admin/realms/{tenantId}`
  call to Keycloak before handling the request. If Keycloak is unreachable, the
  request fails closed rather than serving stale auth state.
- **When to revisit:** add a short-TTL cache (with explicit invalidation on
  suspend) if Tenant Management API request volume makes the per-request realm
  lookup a bottleneck, or if multiple facade replicas require shared
  invalidation.
