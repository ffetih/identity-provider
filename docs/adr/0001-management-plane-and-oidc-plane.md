# ADR-0001: Separate management plane and OIDC plane

Status: Accepted
Date: 2026-12-02

## Context

`identity-provider` is a multi-tenant identity platform rented to companies, backed by Keycloak with one realm per tenant. Four kinds of callers interact with it: the platform operator managing tenant lifecycles; tenant backends managing users, roles, and clients; end users signing in through browsers; and tenant resource servers validating access tokens. Tenants must never see or reach Keycloak's Admin Console, Admin API, internal realms (`master`, `platform`), or operator credentials, and the public management API must remain free of Keycloak-specific concepts. We need to support standard, secure OIDC sign-in and tenant management without exposing Keycloak's administrative surface or turning the facade into a password proxy.

## Decision

Split the platform into two planes with distinct responsibilities and default-deny Ingress rules:

- **Management plane (Spring Boot facade):** Owns tenant onboarding, lifecycle, and engine-agnostic REST APIs (`/v1/tenants/{tenantId}/...` for tenant backends, `/v1/operator/...` for the operator). It talks to Keycloak's Admin API exclusively over the private cluster network (`ClusterIP`) using an internal service account, and enforces platform policies before every mutation (see plan §4.4).
- **Auth / OIDC plane (Keycloak):** Handles end-user sign-in and token issuance directly over standard OIDC (**Authorization Code + PKCE** for browser apps, **Client Credentials** for machine-to-machine) under a single fixed public issuer hostname (`KC_HOSTNAME`). Tenant apps and resource servers discover endpoints and JWKS via `.well-known/openid-configuration`.

Network exposure at Ingress follows an explicit allowlist:

- **Public:** `/v1/tenants/**` on the Spring Boot facade, and only tenant OIDC protocol paths on Keycloak (authorization, token, logout, userinfo, discovery, JWKS, plus the login form's `login-actions` and theme `resources` paths).
- **Never public (blocked at Ingress):** Keycloak Admin Console and `/admin/**`, all `master` and `platform` realm paths, and the Operator API (`/v1/operator/**`, accessed exclusively via `kubectl port-forward`).

Tenant API authentication: see ADR-0002 (planned).

## Alternatives considered

1. **Expose Keycloak's Admin API directly with per-realm admin accounts (no facade):** Give each tenant a realm-scoped Keycloak admin account and let tenant backends call Keycloak's Admin API directly.
   - *Why rejected:* Tenants would see and depend directly on Keycloak (its API, vocabulary, and versioning), preventing the engine from ever being replaced. Realm admins could modify security-relevant settings (re-enable the password grant, weaken password policy, edit or delete the management client, or grant themselves administrative roles), leaving the platform with no enforcement point for policy. Keycloak's Admin API would also have to be reachable from outside the cluster.
2. **Password proxy (ROPC through the facade):** Tenant applications collect raw user passwords and submit them to a facade endpoint (e.g., `/auth/login`), which exchanges them with Keycloak via the OAuth 2.0 Resource Owner Password Credentials grant.
   - *Why rejected:* Deprecated by the OAuth 2.0 Security Best Current Practice and removed in OAuth 2.1; forces tenant applications to handle raw credentials (failing enterprise security reviews); prevents zero-code adoption of standard OIDC libraries (such as Spring Security OAuth2 Client); and blocks future SSO, MFA, and passwordless flows.
3. **Proxy and rewrite all OIDC paths through the facade or reverse proxy:** Hide Keycloak's `/realms/{tenantId}` paths completely behind custom OIDC URLs.
   - *Why rejected:* Places a fragile, security-sensitive rewrite layer on the authentication hot path (issuer `iss` claims, cookies, redirects, and login-form actions break easily across Keycloak upgrades), while standard OIDC clients only configure a single `issuer` URL and resolve paths via discovery anyway.

## Consequences

**Good:**

- Raw end-user passwords never touch tenant applications or the Spring Boot facade.
- Tenant apps and resource servers integrate out of the box with standard OIDC and JWT libraries (e.g., Spring Security OAuth2 Client / Resource Server).
- The Spring Boot facade stays focused on tenant isolation, engine-agnostic API contracts, and policy enforcement rather than re-implementing OIDC flows.
- SSO, MFA, and external IdPs can be added later on the OIDC plane without breaking tenant integrations.
- Keycloak's Admin API, Admin Console, and internal realms remain unreachable from the public internet.

**Bad / costs:**

- The facade's service account is highly privileged (it can manage every tenant realm), so its secret must be tightly protected and rotatable (SOPS; see plan §4.1).
- Two components must be operated and upgraded together: a Keycloak upgrade can change its Admin REST API, so the facade's internal adapter requires integration tests pinned against the target Keycloak version.
- Keycloak's hosted login page and native `/realms/{tenantId}` issuer path are visible on our public auth domain (while the management API remains Keycloak-agnostic).
- A default-deny Ingress allowlist must be maintained, verified by automated tests, and re-checked on Keycloak upgrades in case login or theme asset paths change.
- Customizing the sign-in UI requires maintaining a Keycloak login theme rather than an independent frontend.
- Replacing Keycloak in the future would change the public issuer URL format unless a migration or routing layer is added at that time.
