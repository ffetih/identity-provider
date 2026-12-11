# ADR-0013: Ingress allowlist and the operator's separate door

Status: Accepted
Date: 2026-12-07

## Context

Plan §4.3 says the public entry point is default-deny: only the Tenant API and
a tenant's OIDC endpoints are reachable, while the Admin API (I1), the `master`
and `platform` realms (I2), and the Operator API (I3) are not. ADR-0012 put
Keycloak and the facade on a local k3d cluster with Traefik (bundled with k3s)
as the Ingress controller. Three questions remain:

1. How to express "tenant realms yes, `master` and `platform` no" when tenant
   realm names are created at runtime.
2. Which hostname is public, and how pods resolve it.
3. How the operator signs in once the `platform` realm is no longer public.

## Decision

### 1. A Traefik `IngressRoute` with regex paths, in the local overlay

A standard `networking.k8s.io/v1` Ingress only supports `Exact` and `Prefix`
paths, so it can't say "any realm, but only these five endpoints" without
listing every tenant. Traefik's `IngressRoute` can:

| Route | Paths | Backend |
|---|---|---|
| Tenant API | `/v1/tenants/` prefix | facade |
| OIDC endpoints | `/realms/{tenant}/protocol/openid-connect/(auth\|token\|userinfo\|certs\|logout\|logout/logout-confirm)` and `/realms/{tenant}/.well-known/openid-configuration` | Keycloak |
| Login form | `/realms/{tenant}/login-actions/...` | Keycloak |
| Theme files | `/resources/{version}/(login\|common)/...` | Keycloak |

Everything else gets Traefik's own `404 page not found`, so no route is the
deny rule: there is nothing to forget to block.

- `{tenant}` is `[a-z0-9-]+`, the character set of `TenantId`.
- Traefik regexes are Go RE2, which has no negative lookahead. `master` and
  `platform` fit the tenant pattern, so each Keycloak route adds
  `!PathRegexp(^/realms/(master|platform)/)`. `TenantId` already reserves both
  names, so no tenant can collide with them.
- Dot segments: Traefik 3.3.6 and later collapse `/../` before matching. The
  routes also exclude `..` (and the realm and `login-actions` patterns allow no
  dots) so the rule still holds on an older Traefik.
- Deliberately not routed: device authorization, token introspection and
  revocation, client registration, and the account console. None is needed for
  the flows in the tenant API guide; each can be added later with its own test.

The routes live in `deploy/overlays/local`, not in `deploy/base`: the hostname
is an environment decision, and a base with no route at all exposes nothing.

### 2. Public hostname `id.localtest.me:8080`, the same inside and outside

`localtest.me` is public wildcard DNS for `127.0.0.1`, so the host needs no
`/etc/hosts` edit: the browser goes to the k3d load balancer on port 8080 and
then to Traefik. Keycloak's `KC_HOSTNAME` and the facade's issuer base URL are
`http://id.localtest.me:8080`, so issuers look like
`http://id.localtest.me:8080/realms/acme`.

Inside a pod, `id.localtest.me` would resolve to the pod itself. Two cluster
add-ons in `deploy/k3d/` (kube-system, applied once per cluster) fix that:

- `identity-gateway`: a Service on port 8080 targeting Traefik's `web` port,
  the in-cluster twin of the host's load balancer.
- `coredns-custom`: a CoreDNS `rewrite` of `id.localtest.me` to that Service,
  and an empty authoritative `local.` zone. The host's DNS search list may end
  in `local` (a Windows/WSL DNS suffix); without the zone, lookups such as
  `otlp.monitoring.svc.cluster.local.local` go upstream, where `.local` never
  answers, and every uncached name stalls for seconds before it resolves.

A workload such as a tenant app running in the cluster then uses the same
issuer URL as a browser and passes through the same allowlist. The facade
itself still talks to Keycloak through the internal `keycloak:8080` Service
(ADR-0012 §4).

### 3. The operator's door: port-forward, with its own frontend URL

Keycloak builds every link (issuer, login form action, device verification
URL) from its hostname. With `KC_HOSTNAME` on the public Ingress, a
`port-forward` to the `platform` realm would serve the login page but post the
form to `id.localtest.me:8080/realms/platform/login-actions/...`, which I2
blocks.

Keycloak lets one realm override the hostname with its `frontendUrl`
attribute. Bootstrap sets it on `platform` when
`BOOTSTRAP_PLATFORM_FRONTEND_URL` is configured (`http://localhost:8180` in
the cluster, the operator's `kubectl port-forward svc/keycloak 8180:8080`).
The operator issuer becomes `http://localhost:8180/realms/platform`, and the
facade's `IDENTITY_PROVIDER_OPERATOR_ISSUER` says the same. This refines
ADR-0003 §1, where the operator issuer was `KC_HOSTNAME` + `/realms/platform`.
In Docker Compose nothing changes: the variable is unset and Keycloak's own
hostname is already `localhost:8180`.

The setting is applied during a fresh bootstrap. A cluster bootstrapped before
this change keeps the old `platform` issuer; locally the fix is to recreate
the cluster.

The Admin Console gets no door at all. After bootstrap no human account
exists in `master` (I4), so there is nobody to sign in. Break-glass recovery is
Keycloak's own `kc.sh bootstrap-admin`, run in a one-off pod from the Keycloak
image while Keycloak is stopped (as Keycloak's documentation requires), and
`kcadm.sh` inside the Keycloak pod: it never leaves the cluster. The steps are
in the [Recovery and Rotation Runbook](../modules/operations/pages/recovery-runbook.adoc).

### 4. Verification

`deploy/verify-ingress.sh` sends one request per case and checks whether
Traefik forwarded it (`ROUTED`) or answered with its own 404 (`BLOCKED`). It
covers the allowed paths, I1–I3, encoded and dot-segment variants, case
variants, other Keycloak endpoints, and a wrong `Host` header. It uses a
tenant that doesn't exist, so it needs no data, and it is POSIX `sh` so the
same file runs from the host and from a `curlimages/curl` pod.

## Alternatives considered

1. **Standard Ingress with `Prefix` paths:** portable, but only by listing
   tenants or exposing all of `/realms/`, which would expose `master` and
   `platform`.
2. **Gateway API `HTTPRoute` with `RegularExpression` paths:** the long-term
   portable option, but regex path matching is implementation-specific in
   Gateway API, so it gains no real portability today.
3. **Dynamic hostname (`hostname-strict=false`):** one Keycloak, issuer taken
   from each request's `Host`. Simpler doors, but issuers would follow
   whatever `Host` a client sends, which Keycloak's documentation advises
   against.
4. **A second Ingress host for the operator:** convenient, but it would make
   `platform` reachable through an Ingress, against I2.

## Consequences

**Good:**

- The allowlist is one file, and the script proves it on every cluster.
- Tenant issuers, discovery URLs and the facade's `discoveryUrl` all use one
  hostname, from the host and from pods.
- Operator traffic never touches the public entry point.

**Bad / costs:**

- `IngressRoute` ties the routing to Traefik. Moving to another controller
  means rewriting this file (and re-running the script).
- The Ingress controls only what comes from outside. Isolation inside the
  cluster is the job of NetworkPolicies (ADR-0014).
- Changing the platform frontend URL on an existing installation needs a
  manual update or a fresh bootstrap.
