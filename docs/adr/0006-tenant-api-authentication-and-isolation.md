# ADR-0006: Tenant API authentication, cross-tenant isolation, and I9 enforcement

Status: Accepted
Date: 2026-12-06

## Context

Phase 3 introduces the Tenant Management API (`/v1/tenants/{tenantId}/**`, plan
§5.2), called by each tenant's backend using its confidential `tenant-management`
service-account client. Unlike the Operator API (ADR-0003), which validates tokens
against a single static `platform` realm, the Tenant API serves an open-ended set
of onboarded tenants and must enforce:

- **I5 (cross-tenant isolation):** a credential of Tenant A receives `401` on
  every `/v1/tenants/{B}/...` endpoint (amended from `403` in the plan (`docs/modules/project/pages/plan.adoc`) so
  cross-tenant and unknown-tenant responses stay identical).
- **I9 (suspended tenant refused everywhere):** ADR-0004 notes that disabling a
  tenant's realm stops new token issuance immediately, but access tokens already
  issued remain cryptographically valid for up to 300 s. Signature validation
  alone is not enough to enforce I9 on the Tenant API.
- **Plane and client separation:** end-user tokens from the same tenant, ID
  tokens, operator tokens (`platform`), and `master` tokens must all be refused
  by the Tenant API.

Plan §7 also leaves open what HTTP status the Tenant API should return for a
tenant that does not exist (`404` vs `403` vs `401`).

## Decision

### 1. Dedicated `SecurityFilterChain` for `/v1/tenants/**`

Add a second ordered `SecurityFilterChain` (`@Order(2)`) matching
`/v1/tenants/**`, sitting between the Operator chain (`@Order(1)`,
`/v1/operator/**`) and the fallback deny-all chain (`@Order(3)`, denying
everything except `/actuator/health`; see ADR-0017 for the management port):

- Stateless (`SessionCreationPolicy.STATELESS`), CSRF disabled.
- Reuses `ProblemDetailSecurityHandlers` so 401 and 403 responses are RFC 9457
  `ProblemDetail` payloads with `WWW-Authenticate` headers and no engine terms
  (I11).

### 2. Path-bound per-tenant JWT verification (I5)

The facade **never** uses an unverified `iss` claim from the incoming JWT to
choose a `JwtDecoder` or JWKS URL. Instead, the `{tenantId}` path segment drives
authentication through a fixed order of checks:

1. **Path validation:** parse `{tenantId}` through `TenantId`. Any invalid slug
   or reserved platform name (`master`, `platform`, `admin`, `system`) is
   rejected with `401 Unauthorized` before touching Keycloak or allocating a
   decoder.
2. **Cheap pre-filter (before any Keycloak call):** reject with `401
   Unauthorized` if there is no bearer token, if the token does not parse
   structurally as a JWT, or if its unverified `iss` claim does not equal the
   expected issuer `{identity-provider.issuer-base-url}/realms/{tenantId}`. The
   unverified `iss` is used **only** for early rejection (to avoid hitting
   Keycloak on garbage or obviously wrong-issuer tokens), never to select a
   decoder or grant access.
3. **Single tenant lookup:** call `TenantStore.find(tenantId)` **once** per
   request. The same lookup result serves both the existence gate here and the
   I9 status check in step 5:
   - If the tenant does not exist, or is in `PROVISIONING` (activation gate
     closed, ADR-0005), reject with **`401 Unauthorized`**. No `JwtDecoder` is
     created and no JWKS request is made, keeping the decoder cache bounded.
4. **Cryptographic and claim verification:** for a `READY` tenant (`ACTIVE` or
   `SUSPENDED`), resolve a per-tenant `JwtDecoder` cached by `tenantId` (backed
   by Keycloak's internal JWKS URI
   `{identity-provider.keycloak.base-url}/realms/{tenantId}/protocol/openid-connect/certs`)
   and validate:
   - RS256 signature against that tenant's JWKS;
   - `exp` / `nbf` timestamps;
   - `iss` equals `{identity-provider.issuer-base-url}/realms/{tenantId}`
     (exact match against the path tenant — blocks cross-tenant, `platform`, and
     `master` tokens);
   - `aud` contains `identity-provider-tenant-api` (blocks end-user tokens; note
     the `tenant-api-audience` mapper sets `access.token.claim=true` and
     `id.token.claim=false`);
   - `azp` equals `tenant-management` (defense in depth alongside `aud`, ensuring
     only the facade-provisioned management client can call the Tenant API);
   - `typ` equals `"Bearer"` (defense in depth to explicitly reject ID tokens).
5. **Immediate I9 status check:** using the `Tenant` already fetched in step 3,
   enforce `tenant.status() == TenantStatus.ACTIVE`. If the tenant is
   `SUSPENDED`, reject with **`403 Forbidden`** and problem type
   `urn:problem:identity-provider:tenant-suspended` (so callers can distinguish
   suspension from generic authorization errors without parsing detail text).

Checking status *after* JWT verification means an unauthenticated or
cross-tenant caller still receives `401 Unauthorized` (suspension status is not
leaked to unauthorized callers), while the tenant's own management client
holding a still-valid token receives `403` immediately after suspension —
eliminating the 300 s window.

**Keycloak behaviours to pin before implementation:**
- Verify with a characterization IT whether a disabled Keycloak realm
  (`enabled=false`) still serves its JWKS endpoint
  (`/protocol/openid-connect/certs`). If a disabled realm refuses JWKS fetches
  (relevant only after a facade restart with a cold JWKS cache), JWT
  verification fails closed with `401 Unauthorized`, which still satisfies I9.
- Verify that Keycloak's `client_credentials` access tokens carry `typ: "Bearer"`.

### 3. Status code summary

| Scenario | Status | Problem type / Reason |
| --- | --- | --- |
| Missing or malformed bearer token | `401 Unauthorized` | `unauthorized` (rejected before Keycloak lookup) |
| Invalid or reserved `{tenantId}` in path | `401 Unauthorized` | `unauthorized` (rejected before Keycloak lookup) |
| Unknown tenant (does not exist) | `401 Unauthorized` | `unauthorized` (no extra enumeration oracle; resolves plan §7) |
| Tenant in `PROVISIONING` | `401 Unauthorized` | `unauthorized` (activation gate closed) |
| Cross-tenant token (Tenant B → Tenant A) | `401 Unauthorized` | `unauthorized` (`iss` / signature mismatch, I5) |
| Operator (`platform`) or `master` token | `401 Unauthorized` | `unauthorized` (`iss` / `aud` mismatch) |
| End-user token or ID token from same tenant | `401 Unauthorized` | `unauthorized` (`aud`, `azp`, or `typ` mismatch) |
| Valid tenant token, tenant is `SUSPENDED` | `403 Forbidden` | `tenant-suspended` (immediate I9; or `401` if cold JWKS fetch fails) |
| Valid tenant token, tenant is `ACTIVE` | Allowed | Scoped strictly to the path `{tenantId}` |

Note on enumeration: tenant existence is already public on the OIDC plane
because `{issuer-base}/realms/{tenantId}/.well-known/openid-configuration` is
public by design for tenant applications. Returning a uniform `401` on the
Tenant API ensures this API does not add an *extra* enumeration oracle. The
minor timing difference between an unknown tenant (fast `401`) and an existing
tenant with a bad signature (slightly slower `401`) is accepted for the same
reason.

## Alternatives considered

1. **Short-TTL status cache (e.g. 10–30 s) instead of per-request `TenantStore.find`:**
   Reduces Keycloak Admin API calls, but leaves a 10–30 s window after
   suspension where a suspended tenant can still mutate users or clients,
   weakening I9. At v1 scale (tens of tenants, low-frequency management API
   traffic — end-user OIDC traffic goes directly to Keycloak and never hits this
   path), one internal `GET /admin/realms/{tenantId}` per request that passes
   the pre-filter is acceptable and keeps the facade stateless.
2. **OAuth2 token introspection (`POST .../token/introspect`):**
   Would check both token validity and realm status in one call, but requires
   storing or looking up each tenant's `tenant-management` client secret in the
   facade, violating the single-return secret design (I10) and adding secret
   management complexity.
3. **Return `404 Not Found` for unknown tenants (or `403` for cross-tenant):**
   Would let a caller with any valid tenant token distinguish existing tenants
   from non-existent ones on the Tenant API. Uniform `401` keeps the error
   contract consistent.
4. **Trust the JWT's `iss` claim to select the `JwtDecoder` (`JwtIssuerAuthenticationManagerResolver`):**
   Still requires comparing `iss` against the path `{tenantId}` afterwards, and
   exposes the decoder lookup to untrusted token input. Driving decoder lookup
   from the validated path `{tenantId}` keeps the trust boundary explicit.

## Consequences

**Good:**

- **Immediate I9 enforcement:** suspending a tenant blocks Tenant API calls
  immediately, closing the 300 s access-token window noted in ADR-0004.
- **No extra enumeration oracle:** unknown, invalid, reserved, `PROVISIONING`,
  and cross-tenant requests all return `401 Unauthorized`.
- **Bounded JWKS cache:** `JwtDecoder` instances are only allocated for existing
  `READY` tenants.
- **Defense in depth:** `iss`, `aud=identity-provider-tenant-api`,
  `azp=tenant-management`, and `typ=Bearer` are all required.

**Bad / costs:**

- Every request that passes the pre-filter (syntactically valid JWT with an
  `iss` matching the path `{tenantId}`) triggers one internal
  `GET /admin/realms/{tenantId}` call to Keycloak. A motivated caller could
  still craft unsigned fake JWTs with matching `iss` to amplify load on
  Keycloak; mitigating that belongs to ingress/API rate limiting (open question
  in `docs/modules/project/pages/plan.adoc` §7).
- If Keycloak is unreachable, Tenant API requests fail closed rather than
  serving stale auth state.
- **When to revisit:** add a short-TTL cache (with explicit invalidation on
  suspend) if Tenant Management API request volume makes the per-request realm
  lookup a bottleneck, or if multiple facade replicas require shared
  invalidation.
