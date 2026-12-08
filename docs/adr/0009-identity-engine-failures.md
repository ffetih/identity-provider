# ADR-0009: How identity engine failures reach the API

Status: Accepted
Date: 2026-12-06

## Context

Every Tenant and Operator API call ends in one or more Keycloak calls: the
tenant lookup during authentication (ADR-0006), the signing-key (JWKS) fetch,
and the Admin API call behind the operation itself. Before this decision,
failures reached clients inconsistently:

- Keycloak's own validation (user-profile rules such as prohibited characters
  in names, or a password policy) answered `400`, and the facade turned that
  into `502`, as if the engine were broken.
- Changing a user's email to one another user already has made Keycloak
  answer `409`, which also became `502`.
- An unreachable Keycloak (connection refused, timeout) raised an exception no
  handler knew, so the API answered `500`.
- During authentication, a failing tenant lookup or JWKS fetch was not an
  authentication error at all. The client got a `500`, or a `401` that told it
  to throw away a perfectly good token.

Clients need to tell three situations apart: "fix your request", "this will
not work, don't retry", and "try again shortly".

## Decision

### 1. One mapping, decided where the Keycloak answer is read

`KeycloakAdminApi` already turns every non-2xx answer into an exception. It now
picks the type by status, and its request interceptor catches I/O failures:

| Keycloak outcome | Exception | API answer |
|---|---|---|
| `400` | `KeycloakBadRequestException` (with the field Keycloak named, if any) | mapped by the store, see 2 |
| `409` | `KeycloakConflictException` | mapped by the store to the resource's `409` |
| other `4xx`/`5xx` | `KeycloakAdminException` | `502 identity-backend-error` |
| no answer (connection refused, timeout, DNS) | `KeycloakUnavailableException` | `503 identity-backend-unavailable` + `Retry-After: 5` |
| token endpoint unreachable | `KeycloakUnavailableException` | `503`, as above |
| token refused | `KeycloakTokenException` | `502 identity-backend-error` |

`KeycloakUnavailableException` extends the domain-level
`IdentityBackendUnavailableException`, so the web layer maps it without knowing
about Keycloak.

### 2. Engine validation becomes the API's own validation error

`KeycloakTenantUserStore` maps a `400` on create, update, and password reset to
`InvalidUserException`, so the client gets `400 validation-failed` with the
field Keycloak named (`firstName`, `lastName`, `email`, `username`), or `user`
/ `temporaryPassword` when it named none. Keycloak's message is logged at debug
level only; the response says the field "was rejected by the identity engine's
validation rules" and carries no engine wording (I11).

A `409` on update becomes `409 user-already-exists`. Email is the only unique
field an update can change.

### 3. Engine failures during authentication are `503`, not `401`

- `TenantAuthenticationManagerResolver` turns an identity engine failure in the
  tenant lookup into `IdentityBackendAuthenticationException`.
- `BackendAwareJwtDecoder` wraps both the tenant decoders and the operator
  decoder. Spring reports a bad token (signature, claims, expiry, format) as
  `BadJwtException`, which stays `401`. Any other `JwtException`, such as a
  JWKS endpoint that can't be reached, becomes
  `IdentityBackendAuthenticationException`.
- The bearer entry point answers that exception with `503`, `Retry-After: 5`,
  and **no** `WWW-Authenticate` challenge: the token was never judged, so the
  client must not be told it is invalid.

`IdentityBackendAuthenticationException` extends `AuthenticationException`
directly. Spring rethrows `AuthenticationServiceException` instead of calling
the entry point, which would have brought back the `500`.

### 4. `503` for "no answer", `502` for "wrong answer"

A `502` means the engine answered, but not in a way the facade can use;
retrying the same request is unlikely to help. A `503` means the engine did
not answer at all; the same request will probably work once it is back, and
`Retry-After` says when to try.

### 5. Timeouts on every call to the engine (amendment, Phase 5)

"Did not answer" needs a clock. Without timeouts, a connection whose packets
are dropped (a NetworkPolicy without the right rule, a firewall, a frozen
node) waits for the operating system's TCP timeout, about two minutes, and a
frozen engine can hold a request forever. A local build showed it: on WSL's
mirrored network a closed port drops packets instead of refusing them, and the
two "dead port" test classes took over five minutes.

Every client that calls Keycloak now uses `EngineHttpClients`: the Admin API
client, the client-credentials token client, both JWKS fetches, and the
bootstrap client. Settings, under `identity-provider.keycloak`:

| Setting | Default | Why |
|---|---|---|
| `connect-timeout` | `2s` | Inside the cluster a connection takes milliseconds; anything longer is an outage, so answer `503` fast |
| `read-timeout` | `30s` | A ceiling for a frozen engine, not a target: realm creation on a busy Keycloak takes seconds, and a short limit would turn slow successes into failures |

Both become `503` through the same path as a refused connection: the JDK
client's timeout exceptions are `IOException`s. The clients speak HTTP/1.1:
the engine is plain `http` inside the cluster, where an HTTP/2 upgrade gains
nothing, and through a proxy it fails outright. Tested on k3d (Phase 6):
Traefik drops the `HTTP2-Settings` request header as hop-by-hop but keeps
`Upgrade: h2c`, and Keycloak answers that malformed upgrade with a bare `400`
before routing. Any client that reaches Keycloak through the gateway with the
JDK client's default HTTP/2 hits it; the demo tenant app did, on its token
call.

## Alternatives considered

1. **Map Spring's `ResourceAccessException` in the web layer:** catches more
   places with less code, but ties the API layer to the HTTP client and can't
   see token-endpoint failures, which arrive wrapped in an OAuth2 exception.
2. **Forward Keycloak's validation message:** more precise for the client, but
   leaks engine wording and message keys (I11) and makes the API's contract
   depend on Keycloak's texts.
3. **`504 Gateway Timeout` for timeouts:** technically more exact, but clients
   would handle `503` and `504` the same way, and one code is easier to
   document and retry on.

## Consequences

**Good:**

- Each Keycloak outcome has exactly one API answer, and clients can retry
  safely on `503` alone.
- A Keycloak outage no longer makes clients discard valid tokens.
- The mapping is pinned without a container: `KeycloakAdminApiErrorMappingTest`
  (mock server, a dead port, and a silent socket for the read timeout),
  `KeycloakAdminTokenSupplierTest`, and `IdentityBackendUnavailableSecurityTest`
  (dead port, both API planes). The tests use sub-second timeouts, so they run
  in milliseconds whether the dead port refuses or drops packets.
- The OpenAPI specs document these answers on every operation, from one
  explicit table in `OpenApiErrorResponses`. An operation missing from the
  table fails spec generation, so a new endpoint can't ship undocumented
  errors.

**Bad / costs:**

- Telling a bad token from an unreachable JWKS endpoint relies on Spring's
  `BadJwtException` contract. A future Spring change that reports a bad token
  as a plain `JwtException` would turn that `401` into a `503`; the tenant
  security tests would catch it.
- A Keycloak call that is merely slow past `read-timeout` is reported as
  unavailable. Raise the setting if large admin operations ever need longer.
- The field in a validation error is read from Keycloak's error body with a
  small pattern. If Keycloak changes that body, the field falls back to `user`
  and `KeycloakTenantUserStoreIT` fails.
