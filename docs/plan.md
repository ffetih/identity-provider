# identity-provider — Architecture & v1 Plan

## 1. Purpose

`identity-provider` is a multi-tenant identity service operated as a managed platform and rented to companies. Each company (tenant) gets an isolated identity space for its applications: users, roles, OIDC clients, standard sign-in, and tokens.

Tenants manage that space exclusively through `identity-provider`'s public Tenant API. They never get access to the Keycloak instance underneath or to operator credentials.

**Design principle:** The Spring Boot facade service is a **tenant management, policy, and onboarding facade**, not a password proxy. End-user authentication runs over standard OIDC, so tenant applications never handle raw user passwords.

---

## 2. Actors

- **Operator (platform owner):** Onboards, suspends, and reactivates tenants; issues and rotates tenant API credentials; operates the platform.
- **Tenant backend:** A customer's server-side application. Manages its own users, roles, and OIDC clients through the Tenant API.
- **End user:** A tenant's customer or employee who signs in to a tenant's application.
- **Resource server:** A tenant's API. Validates access tokens using that tenant's public signing keys (JWKS) obtained via OIDC discovery.

---

## 3. Core Architecture & Decisions

### 3.1 Two Planes: Management Plane vs. Auth (OIDC) Plane

```text
                       Internet (Public Ingress)
                                  │
           ┌──────────────────────┴──────────────────────┐
           │                                             │
           ▼                                             ▼
  /v1/tenants/{tenantId}/...                 Tenant OIDC endpoints only
  (Tenant Management API)                    (login, token, discovery, JWKS)
           │                                 [blocks /admin/*, master, platform]
           ▼                                             │
  ┌─────────────────┐     Cluster-internal Admin API     │    ┌────────────┐
  │ Spring Boot     │ ───────────────────────────────────┼──► │  Keycloak  │──► PostgreSQL
  │ Facade          │                                    │    │            │
  │ (Management &   │                                    └──► │            │
  │  Policy Plane)  │                                         └────────────┘
  └─────────────────┘                                         (Admin Console &
           ▲                                                   /admin/* internal)
  kubectl port-forward
  /v1/operator/... (no public Ingress)
           │
       Operator
```

- **Management plane (Spring Boot facade):** Exposes the public Tenant API (`/v1/tenants/{tenantId}/...`) and the internal-only Operator API (`/v1/operator/...`). Communicates with Keycloak's Admin API exclusively over the private cluster network (`ClusterIP`).
- **Auth / OIDC plane (Keycloak):** Handles end-user login, token issuance, logout, OIDC discovery (`.well-known/openid-configuration`), and JWKS. Only these public protocol paths for active tenants are exposed through Ingress; the Keycloak Admin Console and `/admin/**` are never exposed externally.

### 3.2 End-User Sign-In & Machine Clients

- **End-user sign-in:** Standard OIDC **Authorization Code + PKCE**. The user's browser is redirected to `identity-provider`'s login page, authenticates there, and returns to the tenant app with an authorization code that the app exchanges for tokens.
- **No password proxy (ROPC):** Passing end-user passwords through a tenant app or `/auth/login` proxy is explicitly rejected (deprecated by OAuth 2.0 Security BCP, removed in OAuth 2.1, breaks SSO/MFA readiness, and fails enterprise security reviews). Standard OIDC libraries (e.g., Spring Security OAuth2 Client) work out of the box with no custom integration code.
- **Machine-to-machine (M2M):** OAuth 2.0 **Client Credentials** flow — used both by tenant backends calling the Tenant API and by tenant service-to-service clients.

### 3.3 Tenant Isolation Model

- **One Keycloak realm per tenant.** Each tenant gets isolated signing keys (JWKS), user namespaces (no cross-tenant email or username collisions), token lifetimes, password policies, and login branding.
- **v1 scale boundary:** Designed for tens of operator-onboarded B2B tenants (well within single-cluster Keycloak realm limits), not thousands of self-serve free signups.

### 3.4 API Vocabulary & Facade Boundary

- **Engine-agnostic management API:** Public endpoints use `/v1/tenants/{tenantId}/...` (and operator endpoints use `/v1/operator/tenants/...`). Public schemas, DTOs, error codes, and documentation never expose the words `realm` or `Keycloak`. All Keycloak SDK calls stay confined behind an internal adapter layer.
- **`tenantId` rules:** Immutable, URL-safe slug (lowercase alphanumeric and hyphens). Reserved names (`master`, `platform`, `admin`, `system`) are rejected at onboarding.
- **Intentional v1 trade-off on OIDC issuer URLs:** Tenants configure only a single `issuer` URL and resolve all endpoints via `.well-known/openid-configuration` (never hardcoding Keycloak paths). In v1, the issuer URL retains Keycloak's native `/realms/{tenantId}` path rather than introducing fragile reverse-proxy path rewriting.
- **One public issuer:** Keycloak runs with a fixed public hostname (`KC_HOSTNAME`), so every token's `iss` is `https://<auth-domain>/realms/{tenantId}` however the token was requested. In-cluster calls from the facade use the internal Service address.

---

## 4. Security & Trust Boundaries

### 4.1 Operator Identity & Access

- **`master` realm:** Used **only** by `identity-provider`'s own confidential service account to manage tenant realms. No human logs into `master`.
- **`platform` realm:** Dedicated realm for human operator authentication to the Operator API.
- **Bootstrap admin deletion:** The initial Keycloak bootstrap admin account is deleted immediately after environment initialization.
- **No public Ingress for operator access:** The Operator API (`/v1/operator/**`) has no Ingress route; the operator reaches it exclusively via `kubectl port-forward`.
- **Break-glass recovery:** If operator access or service account credentials are lost, recovery is performed from inside the cluster using Keycloak's `kc.sh bootstrap-admin` command, followed by deleting the temporary bootstrap account again.

### 4.2 Tenant Backend Authorization

- Onboarding issues a dedicated confidential `client_credentials` credential bound to that specific tenant.
- The management client lives inside the tenant's own identity space. Every request to `/v1/tenants/{tenantId}/...` validates the bearer token and checks that it was issued by `{tenantId}`'s identity space (issuer), to that tenant's management client, with the `identity-provider-tenant-api` audience. Any mismatch fails closed; cross-tenant attempts return `403 Forbidden`.
- Suspending a tenant disables both Tenant API access and end-user authentication / token issuance for that tenant. Access tokens already issued stay valid until they expire, so access-token lifetime is kept short (5 minutes by default).

### 4.3 Ingress Allowlist (Default-Deny)

| Surface | Exposure | Notes |
| --- | --- | --- |
| Tenant Management API (`/v1/tenants/**`) | Public Ingress | Authenticated via tenant M2M bearer token |
| Tenant OIDC Auth Plane | Public Ingress | Strict allowlist: authorization, token, logout, userinfo, discovery, JWKS, plus the login form's `login-actions` and theme `resources` paths |
| `master` and `platform` realm OIDC paths | **Blocked at Ingress** | Internal cluster / `port-forward` only |
| Keycloak Admin Console & `/admin/**` | **Blocked at Ingress** | Never exposed publicly |
| Operator API (`/v1/operator/**`) | **Blocked at Ingress** | Accessed via `kubectl port-forward` |
| PostgreSQL | Cluster-internal only | Accessible only by Keycloak (and platform metadata store if added) |

### 4.4 Policies the Facade Enforces

The Tenant API is not a pass-through to Keycloak. Before any change, the facade applies platform policy:

- A tenant cannot read, modify, or delete its own management client, and cannot assign administrative or platform roles to anyone.
- Every tenant client has the password grant and the implicit flow disabled; public clients must use PKCE.
- Redirect URIs must be absolute `https` URLs (`http://localhost` and `http://127.0.0.1` are allowed for development clients).
- Passwords set through the Tenant API are temporary: the user must change them at first sign-in.
- Brute-force protection is enabled for every tenant at onboarding.

### 4.5 Security Invariants

Each invariant is checked by an automated test.

1. **I1** Keycloak's Admin API and Admin Console are unreachable from outside the cluster.
2. **I2** The `master` and `platform` realms are unreachable through Ingress.
3. **I3** The Operator API has no Ingress route.
4. **I4** After bootstrap, no human account exists in `master`.
5. **I5** A credential of tenant A receives `401` on every `/v1/tenants/{B}/...` endpoint (consistent with unknown tenants, avoiding an extra existence oracle on the Tenant API).
6. **I6** A token issued by tenant A is rejected by tenant B's resource server (different issuer and signing keys).
7. **I7** A tenant cannot read, change, or delete its management client, or grant administrative roles.
8. **I8** No tenant client can use the password grant or the implicit flow.
9. **I9** For a suspended tenant, sign-in, token issuance, and the Tenant API are all refused.
10. **I10** The management credential is returned exactly once and never written to logs.
11. **I11** Public API schemas, responses, and error messages never contain the words `realm` or `keycloak`, except for the OIDC `issuer` URL and URLs derived from it (such as `discoveryUrl`), which contain `/realms/{tenantId}`.

---

## 5. v1 API Surface & Scope

### 5.1 Operator Plane (`/v1/operator/...`)

- `POST /v1/operator/tenants` — Onboard a tenant (create isolated identity space, default policies, and tenant management client; return `tenantId`, OIDC `issuer` URL, and one-time management credential).
- `GET /v1/operator/tenants` / `GET /v1/operator/tenants/{tenantId}` — Inspect tenant metadata and status (`ACTIVE`, `SUSPENDED`).
- `POST /v1/operator/tenants/{tenantId}/suspend` — Suspend a tenant (blocks sign-in, token issuance, and Tenant API access).
- `POST /v1/operator/tenants/{tenantId}/activate` — Reactivate a suspended tenant.
- `POST /v1/operator/tenants/{tenantId}/credentials/rotate` — Rotate a tenant backend's management client secret. In v1 there is no grace period: the old secret stops working immediately, while already-issued access tokens remain valid for up to 300 s (Keycloak's built-in client secret rotation policy is a later option if zero-downtime routine rotation is needed).

### 5.2 Tenant Management Plane (`/v1/tenants/{tenantId}/...`)

- **Users:** Create, get, list/search, update, enable/disable, delete, and set/reset password (admin-initiated by the tenant backend).
- **Roles (RBAC):** Create, list, and delete tenant roles; assign and unassign roles to users (included in issued JWT access tokens).
- **Clients:** Register, inspect, update, and delete OIDC clients (confidential web apps, public PKCE SPAs/native apps, and M2M service clients) with strict redirect URI and post-logout redirect URI validation; rotate confidential client secrets.
- **Configuration:** Retrieve tenant OIDC `issuer` and discovery URL for configuring tenant apps and resource servers.

### 5.3 Explicitly Not in v1

- Admin or tenant web UI (only the themed OIDC login page is shown to end users)
- Social login or external IdP federation (Google, GitHub, SAML)
- Multi-factor authentication (MFA / TOTP / WebAuthn)
- Email / SMTP flows (self-service password reset, email verification, invite emails) — user lifecycle and password resets are driven via the Tenant API in v1
- Fine-grained authorization (ABAC, policy engine, Keycloak Authorization Services / UMA) — v1 is RBAC only
- Self-service tenant signup and billing / usage metering
- Custom domain per tenant (all tenants share the platform auth domain in v1)
- Keycloak high availability (single Keycloak instance in v1; stateless facade service)

---

## 6. Tech Stack & Delivery Roadmap

### 6.1 Tech Stack

- **Facade service:** Java 25 + Spring Boot 4.x: Spring Web (REST API), Spring Security OAuth2 Resource Server with one JWT validator per tenant issuer, Actuator, and an internal adapter that calls the Keycloak Admin REST API with Spring `RestClient` (service-account token via Spring Security OAuth2 client credentials). No Keycloak client library in production code.
- **Identity engine:** Keycloak 26.x (single instance in v1) backed by PostgreSQL 17
- **Local dev & testing:** Docker Compose for local runs; Testcontainers (`testcontainers-keycloak`) for integration tests against a real Keycloak instance
- **CI:** GitHub Actions (build, tests, container image)
- **Deployment:** Kubernetes on a local k3d cluster, delivered by Argo CD (GitOps), with strict Ingress path allowlisting and `kubectl port-forward` for operator access
- **Secrets:** SOPS + age; operator and service-account secrets are encrypted in Git and decrypted only in the cluster
- **Observability:** Micrometer metrics (Prometheus) on a separate management port (ADR-0017); Prometheus, Grafana, Loki and Alloy from their Helm charts as Argo CD Applications; Keycloak metrics; OpenTelemetry traces later (Phase 6b)
- **Documentation:** this plan and ADRs in `docs/`; an Antora site on GitHub Pages later

### 6.2 Phased Implementation

1. **Phase 1 — Foundation & Bootstrap:** Project structure, Spring Boot skeleton, Docker Compose (Keycloak + PostgreSQL), repeatable bootstrap flow (`master` service account, `platform` realm, bootstrap admin removal), health checks.
2. **Phase 2 — Operator Plane & Tenant Lifecycle:** Tenant onboarding, reserved-name validation, inspect/list, suspend/activate, credential rotation, integration tests.
3. **Phase 3 — Tenant Management API & Isolation:** Tenant-scoped bearer auth with strict cross-tenant negative tests; Users, Roles (RBAC), and OIDC Clients CRUD + secret rotation.
4. **Phase 4 — End-User OIDC Verification:** Minimal themed login page, end-to-end verification of Authorization Code + PKCE sign-in, Resource Server JWT validation via JWKS, M2M client credentials flow, and suspend-blocks-access verification.
5. **Phase 5 — Kubernetes, GitOps & Hardening:** k3d cluster, Kubernetes manifests delivered by Argo CD, SOPS-encrypted secrets, Ingress allowlist verification (confirming `/admin/**`, `master`, `platform`, and `/v1/operator/**` are unreachable externally), and structured audit logging.
   - **Phase 5b — Progressive delivery (optional):** Argo Rollouts canary for the facade; Argo Workflows running the cluster checks (I1–I3, NetworkPolicies) after each sync, triggered by Argo Events.
6. **Phase 6 — Observability & Documentation:** Metrics and logs with a dashboard (Prometheus, Grafana, and Grafana Loki fed by Grafana Alloy, installed from their Helm charts as Argo CD Applications; Loki keeps the ADR-0016 audit log off the node), alerts linked to operational runbooks (onboarding, credential rotation, break-glass recovery), and the documentation site. Facade metrics on a separate management port (ADR-0017).
   - **Phase 6b — Traces:** OpenTelemetry traces from the facade and Keycloak into Grafana Tempo, carried by Alloy; log ↔ trace links in Grafana. `deploy/monitoring` moves to a base + components + profiles layout, with Tempo as its first component.
   - **Phase 6c — Swappable observability profiles:** a second profile next to the Grafana one (Alloy, Loki, Tempo): Fluent Bit, OpenSearch and Jaeger. Switching is one line in `deploy/monitoring/kustomization.yaml`. The facade stays untouched: its contract is JSON on stdout, Prometheus metrics on the management port, and OTLP traces. Done in #137–#146 (ADR-0020); the local cluster runs the OpenSearch profile.
   - Order: runbooks, 6b, 6c (done), then the OpenSearch clean-up (retention, replicas, old indices), the drills, the documentation site (with the screenshots taken during the drills), then the v0.6.0 close-out.
   - **Drills (hands-on):** each runbook is practised on the live cluster, one step and one screen at a time: run the step, read the output, then the next step. Screenshots for the documentation site are taken during the drill; findings go to the drill's issue (label `drill`), fixes to the runbooks in their own pull requests.
     - D1 — Profile round trip: OpenSearch → Grafana → OpenSearch. Done on 2026-12-11 (#152): Loki's volume was being deleted (fixed, #153), stale Grafana data sources (fixed with `prune: true`, #155), the switch gap and the setup Job's rerun written up in ADR-0020 §5.
     - D2 — Investigate a refused request (bad token, other tenant) from its correlation id: audit line and trace, in both profiles. Adds the OpenSearch queries to the operator runbook, whose audit-log section is Loki-only.
     - D3 — Alerts: with auto-sync paused, scale the facade to 0 and stop Keycloak; `IdentityProviderDown`, `KeycloakDown` and `IdentityEngineFailing` fire; recover by the runbook.
     - D4 — Break-glass: recovery runbook §1–4 (temporary master admin, operator password reset, clean-up, I4 check).
     - D5 — Rotations: tenant credentials, the facade's service-account secret, Grafana's and OpenSearch's admin passwords. OpenSearch's is not in the recovery runbook yet: the demo security setup most likely reads `OPENSEARCH_INITIAL_ADMIN_PASSWORD` only on the first start.
     - D6 — A stuck Argo CD sync: merge a change that crash-loops, diagnose it (`operationState`), recover with a revert, Terminate and Sync.
     - D7 — Cluster restart (`k3d cluster stop` / `start`): every Application healthy again, data still there.
     - D8 — The age key is lost (recovery runbook §6). The riskiest one, last, after checking the copy of `keys.txt`.
   - **Notes to fold into the docs** (collected during 6b; sorted out with the documentation site):
     - Keycloak's own HTTP spans record the query string (`url.query`, e.g. `search=alice@acme.com`): an OpenTelemetry Collector behind the `otlp` Service masks query values (`search=***`, names kept). Values never help troubleshooting here (route, path, status, duration, size and error events do), so a full mask is enough. Done in #131/#132, written up in ADR-0019 §2 and §5.
     - The Collector logs `grpc: Server.processRPC failed to write status: ... transport is closing` warnings, most likely from Keycloak's exporter closing its stream early. Harmless so far: `otelcol_receiver_refused_spans` 0 and accepted = sent.
     - Keycloak sends spans outside requests. Measured on 2026-12-11 in OpenSearch: about 500 spans a minute, 99.9 % of all spans; 96 % are one periodic job (`DefaultKeycloakTransactionManager.commit`, `JtaTransactionWrapper.commit` and `SELECT keycloak.OFFLINE_USER_SESSION`, about 50,000 each), then `JGROUPS_PING`. Options: (a) drop Keycloak traces whose root is not an HTTP request (decided per trace, in the Collector), (b) drop these operations by name (simple, breaks when Keycloak renames them), (c) turn off Keycloak's JDBC tracing (also hides the database time inside real logins). First look at one trace's structure in Jaeger. Jaeger also traces its own UI queries (`/api/v3/traces`, `GetTrace`): small, could be turned off.
     - Counting spans: `_cat/indices` counts Lucene documents, and Jaeger's spans keep tags and references as nested documents (about 12 per span); `_count` gives the number of spans.
     - Keycloak's logs are plain text, so the Loki derived field finds no trace id in them (no **View trace** on Keycloak lines). Consider JSON logs for Keycloak or a broader regex.
     - Keycloak's `tracing-sampler-type` is a build-time option: set at runtime it stopped `start --optimized` (crash loop), and Argo CD retried the failed sync until a fixed commit came.
     - A "daily access" cheat sheet: port-forwards (Argo CD, Grafana, Prometheus, operator door), reading the Argo CD and Grafana admin passwords into the clipboard without printing them, test tokens, rollout and image checks, Tempo and Loki queries, managing background port-forwards.
     - Runbook note: an Argo CD sync stuck on a failing deploy (retry/backoff, `operationState`, Terminate and Sync in the UI).
     - Local test data: the test user `alice` in tenant `acme` (temporary password made predictable by shell history expansion) was deleted on 2026-12-10, after rotating `acme`'s management secret. Lesson: never put `!` inside double quotes in bash.
     - 6c: OpenSearch kept every daily index, and Fluent Bit's indices asked for one replica, which a single node can't place (yellow). Fixed by ISM policies (logs 7 days, traces 3 days) and an index template, applied by a PostSync Job (ADR-0020 §6); the indices from before #143 (`jaeger-jaeger-*`) are deleted by hand once.
     - OpenSearch's own daily indices: `security-auditlog-*` is in the logs policy; `top_queries-*` (Query Insights) is left to that plugin. Check that it cleans them up.
     - 6c: switching profiles keeps every backend's PVC, and Grafana keeps a removed datasource until its pod restarts (deploy README, Monitoring step 8).
     - Trace links from applications: a tenant-facing UI such as acme-portal shows the `X-Correlation-Id`, never a link into the monitoring stack (ADR-0019 §6). If operator tools need a link, a stable `trace-ui/trace/{id}` address that each traces component redirects (Grafana Explore or Jaeger) keeps the backend out of them, like `otlp` does for sending.
     - Incoming `traceparent` was trusted at the public door: a caller chose the trace id, and `sampled=00` hid a refused request from tracing. Fixed by a Traefik middleware (ADR-0019 §6).
     - Before production: SSO and roles for Grafana, Dashboards and Jaeger instead of shared admin passwords, with access audited; tail sampling in the Collector (keep errors and slow requests, a share of the rest) instead of `1.0`; retention in OpenSearch (ISM).
     - Grafana's readiness probe timed out 223 times in 39 hours (`/api/health` 503, pod 2/3). Find out why (SQLite lock or CPU/memory on the node) the next time it happens: `curl localhost:3000/api/health`, the grafana container's log, `kubectl top`.

---

## 7. Open Questions

- Do tenants need rate limits or quotas on the Tenant API in v1?
