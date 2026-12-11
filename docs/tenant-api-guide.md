# Tenant API Guide

How a tenant's backend uses the Tenant Management API (`/v1/tenants/{tenantId}/**`)
once an operator has onboarded the tenant. This picks up where the
[Operator Runbook](modules/operations/pages/operator-runbook.adoc) ends: the operator has run step 3 and handed
you the one-time `clientSecret` of your `tenant-management` client.

The examples use tenant `acme`, the facade at `http://localhost:8080`, and Keycloak's
token endpoint at `http://localhost:8180`, as in a local setup. The full contract is
in [`docs/api/tenant-api.yaml`](api/tenant-api.yaml).

## Prerequisites

- The facade is running (Operator Runbook, step 1) and tenant `acme` is onboarded and `ACTIVE`.
- `curl` and `jq` are installed.

## 1. Get a token

The Tenant API accepts only access tokens of the tenant's own `tenant-management`
client, obtained with the `client_credentials` grant (ADR-0006):

```bash
export TENANT_SECRET='<clientSecret from onboarding>'

TENANT_TOKEN=$(curl -fsS -X POST http://localhost:8180/realms/acme/protocol/openid-connect/token \
  -d 'grant_type=client_credentials' \
  -d 'client_id=tenant-management' \
  -d "client_secret=$TENANT_SECRET" | jq -r .access_token)
```

Tokens live 5 minutes; request a new one when it expires. A token of tenant `acme`
works only on `/v1/tenants/acme/**`: on any other tenant's path it gets `401` (I5).

## 2. Read your OIDC configuration

```bash
curl -fsS http://localhost:8080/v1/tenants/acme/configuration \
  -H "Authorization: Bearer $TENANT_TOKEN" | jq .
```

Returns `tenantId`, `issuer` and `discoveryUrl`. Configure your applications and
resource servers with these values.

## 3. Register an OIDC client

```bash
curl -i -sS -X POST http://localhost:8080/v1/tenants/acme/clients \
  -H "Authorization: Bearer $TENANT_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
        "clientId": "web-portal",
        "displayName": "Web Portal",
        "type": "WEB_CONFIDENTIAL",
        "redirectUris": ["https://portal.acme.com/callback"],
        "postLogoutRedirectUris": ["https://portal.acme.com/"]
      }'
```

- `type` is `WEB_CONFIDENTIAL` (server-side web app), `PUBLIC_PKCE` (SPA or native
  app) or `SERVICE_M2M` (machine-to-machine).
- Redirect URIs must be absolute `https://` URLs without wildcards or fragments;
  `http://localhost` and `http://127.0.0.1` are allowed for development.
- `postLogoutRedirectUris` (optional, same rules) are where the client may send
  users after they sign out. Without them, a logout that asks to return to your
  app is refused. `SERVICE_M2M` clients can't have them. A `PUT` replaces both
  lists, so send them again when you update a client.
- Confidential types return a `clientSecret` **once**, with `Cache-Control: no-store`
  (I10). Rotate it later with `POST /clients/{clientId}/credentials/rotate`.
- No client can use the password grant or the implicit flow, and public clients must
  use PKCE with `S256` (I8). The `tenant-management` client itself can't be read or
  changed here (`403 protected-client`, I7).

## 4. Create a user

```bash
USER_ID=$(curl -fsS -X POST http://localhost:8080/v1/tenants/acme/users \
  -H "Authorization: Bearer $TENANT_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
        "username": "alice",
        "email": "alice@acme.com",
        "firstName": "Alice",
        "lastName": "Smith",
        "temporaryPassword": "Change-Me-Now-1!"
      }' | jq -r .id)
```

- Usernames are 3–64 characters: lowercase letters, digits, `.`, `_`, `@` and `-`,
  starting and ending with a letter or digit. The `service-account-` prefix is
  reserved (ADR-0007).
- The password is always **temporary**: the user must change it at the first sign-in
  (`passwordChangeRequired: true`). It is never returned or logged.
- Search with `GET /users?search=ali`; it matches username, email, first and last name.

Update the profile, or disable the user. `enabled` is required; omitted profile
fields keep their current value:

```bash
curl -fsS -X PUT http://localhost:8080/v1/tenants/acme/users/$USER_ID \
  -H "Authorization: Bearer $TENANT_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"firstName": "Alicia", "enabled": true}' | jq .
```

Set a new temporary password (`204 No Content`):

```bash
curl -fsS -X PUT http://localhost:8080/v1/tenants/acme/users/$USER_ID/password \
  -H "Authorization: Bearer $TENANT_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"temporaryPassword": "Another-Temp-2!"}'
```

## 5. Create a role and assign it

```bash
curl -fsS -X POST http://localhost:8080/v1/tenants/acme/roles \
  -H "Authorization: Bearer $TENANT_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"name": "orders:read", "description": "Read orders"}' | jq .

curl -fsS -X PUT http://localhost:8080/v1/tenants/acme/users/$USER_ID/roles/orders:read \
  -H "Authorization: Bearer $TENANT_TOKEN"

curl -fsS http://localhost:8080/v1/tenants/acme/users/$USER_ID/roles \
  -H "Authorization: Bearer $TENANT_TOKEN" | jq .
```

- Role names are 2–64 lowercase characters and may contain `.`, `_`, `:` and `-`.
  Keycloak's built-in names (`offline_access`, `uma_authorization`, `default-roles-*`)
  are reserved.
- Only roles created through this API exist for you: built-in and admin roles can't be
  read or assigned (I7, ADR-0008).
- Assign (`PUT`) and unassign (`DELETE`) are idempotent. Deleting a role removes it
  from every user.

## 6. Handle errors

Every error is an RFC 9457 problem (`application/problem+json`) with a stable `type`:

```json
{
  "type": "urn:problem:identity-provider:user-already-exists",
  "title": "User Already Exists",
  "status": 409,
  "detail": "A user with username 'alice' or the same email already exists",
  "instance": "/v1/tenants/acme/users"
}
```

| Status | Meaning | What to do |
|---|---|---|
| `400 validation-failed` | The request breaks a rule; `errors` names the fields | Fix the request |
| `401` | Missing, expired or wrong-tenant token | Get a new token (step 1) |
| `403 tenant-suspended` | The operator suspended your tenant | Contact the operator |
| `403 protected-client` | The `tenant-management` client can't be changed here | Don't retry |
| `404` | The client, user or role doesn't exist (in your tenant) | Check the ID |
| `409` | Already exists, or conflicts with the current state | Don't retry the same request |
| `502 identity-backend-error` | The identity engine answered with an error | Retry later; report the `correlationId` if it persists |
| `503 identity-backend-unavailable` | The identity engine is unreachable | Retry after the `Retry-After` seconds |

Every response carries an `X-Correlation-Id` header. Quote it when you report a problem: the
operator finds the matching log lines with it. You can also send your own id in the
`X-Correlation-Id` request header (letters, digits, `.`, `_`, `-`, up to 64 characters) to follow
one request through your system and ours; any other value is replaced.

See ADR-0009 for how engine failures are mapped and ADR-0016 for correlation ids.

## 7. Sign users in and protect your APIs

Your applications talk to your tenant's OIDC endpoints directly, using the
`issuer` from step 2; the facade is not in that path (ADR-0001).

- **Sign-in:** use Authorization Code with PKCE (`S256`). Users see your tenant's
  unbranded login page (ADR-0010), and anyone created in step 4 must set a new
  password on the first sign-in.
- **Sign-out:** send users to the `end_session_endpoint` from the discovery
  document with `id_token_hint` and a `post_logout_redirect_uri` you registered
  in step 3 (Spring's `OidcClientInitiatedLogoutSuccessHandler` does this).
- **Roles:** tenant roles arrive in the **access token** under
  `realm_access.roles`, not in the ID token. Read them from the access token.
- **Resource servers:** validate signature and `iss` against your issuer. Inside
  one tenant, any client's token passes that check, so also allowlist the
  calling clients with the `azp` claim, and authorize operations with roles
  (ADR-0011). Machine (`SERVICE_M2M`) clients can't hold roles in v1, so for them
  `azp` is the only check.
- **Suspension:** after the operator suspends your tenant, new sign-ins and
  tokens are refused, but access tokens issued before stay valid until they
  expire (at most 5 minutes, ADR-0004).

All of this is verified end to end in `EndUserOidcIT`.
