# ADR-0003: Operator authentication for the operator plane

Status: Accepted (operator issuer refined by ADR-0013 §3)
Date: 2026-12-03

## Context

The Operator API (`/v1/operator/**`) manages tenant lifecycles: onboarding,
inspecting, suspending, reactivating, and rotating tenant credentials. Per
plan §4.1 and §4.3, `/v1/operator/**` has no public Ingress route (invariant I3)
and is reached over `kubectl port-forward`, while the human operator account
lives in the dedicated `platform` realm with the `operator` role (ADR-0002).
Even behind `port-forward`, the Operator API must require strong authentication
and authorization rather than trusting network position alone. Per ADR-0001, the
OAuth password grant is forbidden, and v1 has no admin web UI (plan §5.3).

## Decision

### 1. Token validation on `/v1/operator/**`

The operator plane gets its own Spring Security `SecurityFilterChain`, scoped
with `securityMatcher("/v1/operator/**")` and configured as an OAuth2 Resource
Server (JWT) bound to the `platform` realm issuer. The tenant plane (Phase 3)
will add a second, separate `SecurityFilterChain` with per-tenant issuers so the
two planes stay isolated in code as well as in Keycloak.

Every request to `/v1/operator/**` must present a valid bearer token passing
four checks:

1. **Signature:** verified against the `platform` realm's JWKS, fetched over
   Keycloak's internal address (never through public Ingress, preserving I2).
2. **Issuer (`iss`):** must match the configured `platform` realm issuer URL
   (`KC_HOSTNAME` + `/realms/platform`), rejecting tokens from `master` or any
   tenant realm.
3. **Audience (`aud`):** must contain `identity-provider-operator-api`,
   preventing tokens minted for other `platform` clients (such as Keycloak's
   built-in `account` console) from calling the Operator API.
4. **Role:** `realm_access.roles` must contain `operator`, mapped via a custom
   `JwtAuthenticationConverter` to `ROLE_operator` and enforced with
   `hasRole("operator")`.

All other paths are denied by default, except `/actuator/health`, which stays
unauthenticated for probes. (Since ADR-0017 Actuator is served on the
management port 9000 only, together with `/actuator/prometheus`.)

### 2. How the operator obtains a token

The operator obtains access tokens using the **OAuth 2.0 Device Authorization
Grant (RFC 8628)** through a public client `operator-cli` in the `platform`
realm:

- Bootstrap (extending ADR-0002 step 4) idempotently ensures `operator-cli` in
  `platform` with Device Authorization Grant enabled, standard flow, password
  grant, and implicit flow disabled, and an audience protocol mapper targeting
  `identity-provider-operator-api`.
- From the terminal, the operator requests a device code, opens the verification
  URL in a browser to sign in (supporting `UPDATE_PASSWORD` on first login and
  future MFA), and polls the token endpoint to receive a short-lived access
  token.

## Alternatives considered

1. **Authorization Code + PKCE with a `localhost` loopback redirect (RFC 8252):**
   Standard for native desktop apps and slightly more resistant to device-code
   phishing, but requires a local HTTP callback listener and PKCE helper tool to
   capture the authorization code, and is awkward over SSH/bastion sessions.
   Because v1 has a single human operator on a private `port-forward` channel
   and no dedicated CLI binary, Device Authorization Grant works with two plain
   `curl` calls and any browser. The facade's JWT validation is identical either
   way, so a PKCE client can be added later without changing the API.
2. **Password grant (ROPC) against `platform`:**
   Simple from `curl`, but explicitly rejected by ADR-0001, fails when
   `UPDATE_PASSWORD` or MFA is active, and encourages storing the operator's
   password in shell scripts.
3. **Static API key / shared secret for `/v1/operator/**`:**
   Zero Keycloak dependency, but re-invents credential storage, rotation, and
   expiry instead of reusing the `platform` realm already created in ADR-0002.
4. **Rely on `kubectl port-forward` alone (no auth on `/v1/operator/**`):**
   Rejected as a defense-in-depth violation; any compromised pod or workload with
   cluster network access could onboard or suspend tenants.

## Consequences

**Good:**

- Defense in depth: `/v1/operator/**` requires both private network access (I3)
  and a short-lived, audience-scoped, role-checked JWT from `platform`.
- Separating the operator and tenant `SecurityFilterChain` definitions keeps the
  two trust boundaries explicit in code.
- No custom CLI binary or local callback server is needed in v1; `curl` plus a
  browser is enough.
- First-login `UPDATE_PASSWORD` and future MFA work natively without changing
  the login workflow.
- Tenant realms and `master` cannot authenticate to `/v1/operator/**` (distinct
  issuer, keys, and audience).

**Bad / costs:**

- The device verification URL (`verification_uri`) is built from `KC_HOSTNAME`,
  while the Ingress blocks `platform` (I2). Locally (`KC_HOSTNAME=http://localhost:8180`)
  this works directly, but in Kubernetes the operator must reach that URL
  through a private path (port-forward with matching hostname resolution, or a
  separate admin hostname). To be decided in Phase 5. Likewise, the facade must
  configure `jwk-set-uri` (internal) separately from the expected `issuer`
  (`KC_HOSTNAME`).
- Obtaining a token requires an interactive browser approval step; automated
  integration tests verify the device endpoint separately, use Spring Security
  test JWTs for edge cases, and use a test-only confidential client in
  `platform` for real Keycloak-signed tokens.
- Spring Security does not read Keycloak's nested `realm_access.roles` claim out
  of the box, so the facade must maintain a small custom
  `JwtAuthenticationConverter`.
- Bootstrap (ADR-0002 step 4) must be extended to provision `operator-cli` and
  its audience protocol mapper idempotently.
