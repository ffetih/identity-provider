# ADR-0010: Minimal custom login theme

Status: Accepted
Date: 2026-12-07

## Context

End users sign in directly against Keycloak's OIDC endpoints (ADR-0001). By
default, Keycloak renders its `keycloak.v2` theme, which carries Keycloak
branding and PatternFly assets — violating invariant I11 on user-facing pages.
Even Keycloak's unstyled `base` theme injects a `<script type="importmap">`
referencing `/common/keycloak/vendor/rfc4648/rfc4648.js`.

Plan §6.2 requires a minimal themed login page for Phase 4 that displays the
tenant's `displayName` without exposing engine branding.

## Decision

1. **Extend `base`, override only the outer frame.**
   `themes/identity-provider/login/` sets `parent=base` in `theme.properties`,
   provides a minimal `template.ftl` implementing the `registrationLayout`
   macro, and styles the page with a single self-contained stylesheet
   (`resources/css/login.css`). All standard Keycloak forms (`login.ftl`,
   `login-update-password.ftl`, `error.ftl`) are inherited from `base`.
2. **Safe tenant branding and zero external requests.**
   `template.ftl` renders the tenant's `displayNameHtml` through `kcSanitize`,
   sets `<meta name="robots" content="noindex, nofollow">`, and omits the
   `common/keycloak` importmap. `login.css` uses system fonts only (no
   `@import` or external URLs).
3. **Applied automatically at onboarding.**
   `KeycloakTenantStore#configure` sets `loginTheme: "identity-provider"` on
   every tenant realm during onboarding.
4. **Distribution across environments.**
   - Local development (`compose.yaml`): bind-mounts `./themes/identity-provider`
     read-only into `/opt/keycloak/themes/identity-provider`.
   - Integration tests (`KeycloakContainers`): copies the directory into every
     test container and fails fast if the directory is missing.
   - Kubernetes (Phase 5): will package `themes/identity-provider` into the
     cluster deployment (custom image layer or mounted volume) and keep
     `/realms/{tenant}/account` out of the public Ingress allowlist (plan §3).

## Consequences

**Good:**
- Minimal surface area to maintain across Keycloak upgrades: only one layout
  template and one CSS file.
- Verified end to end in `EndUserOidcIT` (login page, stylesheet delivery, and
  suspended-tenant error page all carry zero `keycloak` references).

**Trade-offs & follow-ups:**
- The minimal `template.ftl` intentionally omits the stock template's language
  picker and "attempted username / restart login" link on required-action
  pages; acceptable for v1.
- Omitting Keycloak's `<script type="importmap">` (which loads
  `common/keycloak/vendor/rfc4648/rfc4648.js`) works for password login, but
  if passkeys or WebAuthn are enabled in the future their scripts will require
  bringing that import map back into `template.ftl`.
- Tenants onboarded before this theme existed keep the previous theme until
  migrated (noted in the Operator Runbook (`docs/modules/operations/pages/operator-runbook.adoc`)).
- Per-tenant visual branding (custom logo and colours, plan §3.3) is deferred
  to a later release; v1 differentiates tenants by `displayName`.
