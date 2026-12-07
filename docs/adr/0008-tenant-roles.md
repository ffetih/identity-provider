# ADR-0008: Tenant roles — managed realm roles only

Status: Accepted
Date: 2026-12-06

## Context

Plan §5.2 gives tenants role-based access control: create, list, and delete
roles, and assign them to users, so the roles appear in the users' access
tokens. Roles live in the tenant's realm, which also holds roles the tenant
must never touch:

- Keycloak's built-in realm roles: `default-roles-<tenant>` (a composite every
  new user gets), `offline_access`, and `uma_authorization`.
- The `realm-management` client roles (`realm-admin`, `manage-users`,
  `manage-clients`, …). Assigning one of these to a user would hand that user
  admin rights over the realm, which is exactly what I7 forbids ("no admin role
  grants").

Tenant roles cannot grant rights on the Tenant API itself. That API derives its
authorities from the tenant's status (ADR-0006, step 5), never from roles in the
token, so a tenant role named `tenant_management` would mean nothing to it.

## Decision

### 1. A tenant role is a realm role the facade created

`KeycloakTenantRoleStore` creates realm roles with the attribute
`identity-provider.managed=true` (the same marker managed clients carry) and
treats every other role as non-existent. Find, list, delete, assign, and
unassign only see managed roles, so built-in roles answer 404. Client roles,
including `realm-management`'s, are never reachable: the store only uses the
realm-role endpoints.

### 2. Role names are constrained and Keycloak's built-ins are reserved

`RoleName` accepts 2–64 characters: lowercase letters, digits, `.`, `_`, `:`
and `-`, starting with a letter and ending with a letter or digit (so
`orders:read` and `billing.admin` work). `offline_access`, `uma_authorization`,
and anything starting with `default-roles-` are rejected as reserved, which
keeps a tenant role from ever being confused with a built-in one.

### 3. Roles are assigned to tenant users only

Assign, unassign, and listing a user's roles first look the user up through
`TenantUserStore`. That lookup hides service-account users (ADR-0007) and users
of other tenants, so a role can't be given to the `tenant-management` service
account or to a user ID from another tenant: both answer 404.

### 4. Assign and unassign are idempotent

Assigning a role the user already has, or unassigning one the user doesn't
have, succeeds and changes nothing. The service checks the user's current
roles before unassigning, so it never asks Keycloak to remove a mapping that
doesn't exist. A user's role list only shows managed roles; the
`default-roles-<tenant>` composite every user carries stays hidden.

### 5. Deleting a role removes it from every user

Keycloak drops a role's mappings when the role is deleted. The Tenant API does
not refuse to delete a role that is still assigned.

### 6. HTTP surface

| Method | Path | Answer |
|---|---|---|
| `GET` / `POST` | `/v1/tenants/{tenantId}/roles` | list / 201 |
| `GET` / `DELETE` | `/v1/tenants/{tenantId}/roles/{roleName}` | 200 / 204 |
| `GET` | `/v1/tenants/{tenantId}/users/{userId}/roles` | the user's tenant roles |
| `PUT` / `DELETE` | `/v1/tenants/{tenantId}/users/{userId}/roles/{roleName}` | assign / unassign, 204 |

`PUT` fits assignment because it is idempotent (decision 4).

## Alternatives considered

1. **A deny-list of built-in role names instead of a managed marker:** breaks
   silently when Keycloak adds a built-in role, and can't tell a tenant role
   from one an administrator created by hand. The marker is an allow-list.
2. **Client roles on a per-tenant "application" client:** closer to
   fine-grained app permissions, but every tenant app would need client-role
   mappers to see them. Realm roles land in `realm_access.roles` in every
   access token with no extra setup.
3. **Composite roles:** useful later, but they let one role pull in others,
   including built-ins, so they would need their own I7 guard. Out of scope for
   v1.

## Consequences

**Good:**

- I7 holds by construction: only roles the facade created can be assigned, and
  they can only go to tenant users.
- Built-in roles stay out of the API, which also keeps engine details out of it
  (I11).

**Bad / costs:**

- Listing a user's roles needs two calls: the user's realm-role mappings (which
  Keycloak returns without attributes) and the managed role list to filter
  them.
- A role an administrator creates by hand in Keycloak is invisible to the
  tenant until it carries the marker.
- That roles really appear in access tokens is verified end to end in
  `EndUserOidcIT#authorizationCodePkceForcedPasswordChangeResourceServerValidationAndI6`.
