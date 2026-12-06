# ADR-0007: Tenant users — identifiers, service accounts, and update semantics

Status: Accepted
Date: 2026-12-06

## Context

Phase 3 adds user management to the Tenant API (`/v1/tenants/{tenantId}/users`,
plan §5.2). Users live in the tenant's own Keycloak realm (one realm per tenant,
plan §3.3), and the facade reaches them through the Admin API. Building the
store (#79) and the controller raised questions the plan does not answer:

- **Which identifier goes in the URL?** The candidates are the username, an ID
  the facade mints itself, or the ID Keycloak assigns.
- **What is a "user"?** Every realm also contains service-account users, one
  behind each client with service accounts enabled. That includes the
  `tenant-management` client the tenant uses to call this API. A tenant already
  knows that service account's user ID: it is the `sub` claim of its own access
  token.
- **What does `PUT` do with an omitted field?** Either it keeps the current
  value, or it clears it.
- **How are passwords set?** Plan §4.4 requires every password set through the
  Tenant API to be temporary.

## Decision

### 1. `UserId` is Keycloak's user ID, treated as an opaque string

The `{userId}` path segment is the ID Keycloak assigns to the user (a UUID
today). The domain treats it as an opaque, non-blank string: `UserId` does not
validate the UUID format, so the domain does not encode Keycloak's ID scheme.
An unknown or malformed ID is simply not found (404).

### 2. Service-account users are not tenant users

`KeycloakTenantUserStore` hides service-account users from `find` and `list`.
Get, update, password reset, and delete all go through `find`, so they answer
404 for a service account. This extends I7: the `tenant-management` client is
protected (ADR-0006, #74), and its service-account user is protected too.

A service-account user is recognised by its username prefix,
`service-account-`. Keycloak names these users `service-account-<clientId>`. The
`serviceAccountClientId` field is not populated in user responses (pinned in
`docs/keycloak-behaviour.md`), so the prefix is the only reliable signal.
`Username` reserves the prefix, so no tenant user can carry it. That prevents a
user being hidden by mistake, and a user that looks like a service account.

### 3. `PUT /users/{userId}` requires `enabled` and keeps omitted profile fields

`enabled` is a required `Boolean`, the lesson from #74: a missing flag must be a
400, never a silent `false`. `email`, `firstName`, and `lastName` are optional.
An omitted, `null`, or blank value keeps the current value. This is what
Keycloak does with `null` fields in a user `PUT`, and
`KeycloakTenantUserStoreIT` pins it. In v1 a profile field can be changed but
not cleared.

### 4. Temporary passwords through `PUT /users/{userId}/password`

The body is `{"temporaryPassword": "…"}` and the answer is `204 No Content`.
Keycloak marks the user `UPDATE_PASSWORD`, so the password must be changed at
the next sign-in (plan §4.4). `PUT` fits because setting the credential is
idempotent: the same request twice leaves the same state. Passwords are never
returned, never logged, and redacted from `toString()` (I10). Logs identify
users by ID and username, not by email or name.

### 5. Duplicates are `409 user-already-exists`, per tenant

Keycloak rejects a duplicate username, and also a duplicate email (realms keep
the default `duplicateEmailsAllowed=false`). Both become `409` with a message
that names both possibilities. Uniqueness is per tenant: the same username and
email can exist in two tenants, with different IDs.

### 6. Cross-tenant user IDs are 404

ADR-0006 binds the token to the path tenant. After that, a user ID resolves
only in that tenant's realm, so another tenant's user ID is not found (404). The
response says nothing about whether the ID exists elsewhere.

## Alternatives considered

1. **Username in the path:** readable, but usernames contain `@` and `.`, and a
   later "rename user" feature would change the resource's URL. An ID stays
   stable.
2. **A facade-minted ID stored as a user attribute:** decouples the API from
   Keycloak's IDs, but needs an attribute search on every lookup and a second
   source of truth. It earns nothing while Keycloak is the only store.
3. **Hide service accounts by asking Keycloak for each client's
   service-account user:** exact, but costs one call per client on every list.
   The reserved prefix gives the same guarantee with no calls.
4. **`PUT` clears omitted fields (full replacement):** the purist `PUT`, but it
   needs a way to clear a field in Keycloak that we have not characterised, and
   it turns a forgotten field into data loss.

## Consequences

**Good:**

- Stable URLs, no extra lookups, and no engine terms in responses (I11: the ID
  is opaque).
- The management service account can't be read, disabled, given a password, or
  deleted through the Tenant API.
- An incomplete `PUT` can't disable a user or wipe a profile field.

**Bad / costs:**

- IDs are tied to Keycloak. Realm export/import keeps them, but moving off
  Keycloak would need an ID mapping.
- A profile field can't be cleared in v1.
- Keycloak's own validation (user-profile rules such as prohibited characters
  in names, or a future password policy) answers `400`. The facade still turns
  that into `502`. Follow-up: map a Keycloak `400` on user writes to `400
  validation-failed`.
