# ADR-0005: Tenant onboarding as a resumable process

Status: Accepted
Date: 2026-12-04

## Context

Onboarding a tenant (`POST /v1/operator/tenants`) requires multiple Keycloak
Admin API calls: creating the realm, applying default security policies,
ensuring the tenant's management client with its audience mapper and generated
secret, and activating the realm. Keycloak has no multi-request transactions;
if a later step fails, the realm already exists. ADR-0004 stores tenant
metadata in the Keycloak realm itself, with no facade database. We need a
failure-handling strategy that never exposes a half-configured tenant and lets
the operator recover cleanly.

## Decision

Combine an **activation gate** with **resumable, idempotent onboarding** using
one additional namespaced realm attribute, `identity-provider.state`
(`PROVISIONING` or `READY`):

1. Create the realm with `enabled=false`, `identity-provider.tenant=true`,
   `identity-provider.created-at=<UTC ISO-8601>`, and
   `identity-provider.state=PROVISIONING`.
2. Run all idempotent "ensure" steps: default realm policies (brute-force
   protection, short access-token lifetime), the tenant management client
   (with a newly generated secret), and its `identity-provider-tenant-api`
   audience mapper.
3. Perform a **single final realm update**: `enabled=true` and
   `identity-provider.state=READY`.
4. Return `201 Created` with `tenantId`, `issuer`, and the management
   credential once (invariant I10).

API status is derived solely from the realm's `enabled` flag and
`identity-provider.state` (refining ADR-0004):

| `enabled` | `identity-provider.state` | API status |
| --- | --- | --- |
| `false` | `PROVISIONING` | `PROVISIONING` |
| `true` | `READY` | `ACTIVE` |
| `false` | `READY` | `SUSPENDED` |

Any other combination (for example `enabled=true` with `state=PROVISIONING`, or
a missing `state` attribute) is reported as `PROVISIONING` and logged as a
warning, so an inconsistent tenant is never presented as `ACTIVE`.

Suspend and activate toggle only `enabled` and are allowed only for tenants in
`READY`; for a tenant in `PROVISIONING` they return `409 Conflict`. Only
onboarding moves a tenant from `PROVISIONING` to `READY`.

**Retry semantics:**

- `POST /v1/operator/tenants` for a `tenantId` in `PROVISIONING` resumes
  onboarding from the idempotent ensure steps, generates a fresh management
  secret (since the earlier response never reached the operator), completes
  step 3, and returns `201 Created`.
- `POST /v1/operator/tenants` for a `tenantId` in `READY` (whether `ACTIVE`
  or `SUSPENDED`) returns `409 Conflict` (`TenantAlreadyExistsException`).

Invariant **I10** therefore holds precisely as: the management credential is
returned **exactly once per successful onboarding** and never logged.

## Alternatives considered

1. **Activation gate only (create disabled, enable last, no `state` attribute):**
   Prevents half-configured tenants from being usable, but a crashed onboarding
   looks identical to a `SUSPENDED` tenant in `GET /v1/operator/tenants`, and
   retrying `POST` cannot distinguish a failed onboarding from a duplicate.
2. **Compensation (delete the realm on failure):**
   Simple when Keycloak is healthy, but if Keycloak is unreachable or the
   `DELETE` itself fails, an orphaned half-configured realm is left behind with
   no clean retry path.
3. **Facade-owned provisioning table (`PENDING → ACTIVE`) + reconciliation job:**
   Re-introduces the dual-write problem and database overhead rejected for v1
   in ADR-0004.

## Consequences

**Good:**

- No half-configured tenant is ever reachable for sign-in or token issuance
  (`enabled=false` until the final step).
- Single store preserved (ADR-0004): no facade database and no dual-write.
- Operators recover from mid-onboarding failures simply by retrying the same
  `POST /v1/operator/tenants` request.
- `PROVISIONING` and `SUSPENDED` are clearly distinguished in the API.

**Bad / costs:**

- Adds one attribute (`identity-provider.state`) alongside `enabled` (slightly
  refining ADR-0004's "status lives only in `enabled`", though `enabled` still
  remains Keycloak's sole runtime enforcement switch).
- If step 3 succeeds in Keycloak but the HTTP `201` response is lost before
  reaching the operator, a retry returns `409 Conflict` and the operator does
  not have the secret; recovery is to call
  `POST /v1/operator/tenants/{tenantId}/credentials/rotate`.
- Concurrent `POST` requests for the same new `tenantId` can race on realm
  creation (`409` from Keycloak) or on updating `PROVISIONING`; acceptable for
  v1's single operator, to be guarded if multi-operator concurrency is added.
