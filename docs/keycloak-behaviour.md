# Keycloak behaviour we rely on (26.8.2)

Characterization tests: if one of these fails after a Keycloak upgrade,
Keycloak's behaviour changed.

| Behaviour | Pinned by |
|---|---|
| A custom service-account client needs the `kc-admin-api` client scope to call the Admin API (401 otherwise) | `KeycloakAdminApiIT` (#7) |
| The creator of a realm can administer it with the same cached token | `KeycloakAdminApiIT` (#23) |
| `GET /admin/realms` lists only realms the service account created, including disabled ones, with attributes | `KeycloakAdminApiIT` (#27) |
| `GET /admin/realms` returns 403, not `[]`, when the account has created no realms | `KeycloakAdminConfigurationIT` |
| A PUT that includes a client secret updates `client.secret.creation.time` | `KeycloakAdminApiIT` |
| Password login for a deleted user returns 400 `invalid_grant` | `BootstrapProfileIT` |
| `master` access tokens live 60 s, equal to Spring's default clock skew | `KeycloakAdminConfigurationIT` |
| Usernames are stored in lowercase | `KeycloakAdminApiIT` (#8) |
| `PUT /admin/realms/{realm}` replaces custom `attributes` (unspecified keys are dropped); callers must read-modify-write | `KeycloakAdminApiIT` (#45) |
| `PUT /admin/realms/{realm}` without an `attributes` key leaves custom attributes untouched | `KeycloakTenantStoreIT` (#56) |
| Wrong client secret on `client_credentials` returns 401 `unauthorized_client` (RFC 6749 specifies `invalid_client`) | `KeycloakTenantStoreIT` (#45) |
| Token request against a disabled realm returns 403 `access_denied` (`Realm not enabled`) | `KeycloakTenantStoreIT` (#45) |
| Device authorization request against a disabled realm returns 400 Bad Request (HTML error page) | `KeycloakTenantStoreIT` (#56) |
| `client_credentials` access tokens carry `typ: "Bearer"` and `azp: "<clientId>"` | `KeycloakTenantStoreIT` (#70) |
| A disabled realm (`enabled=false`) still serves its JWKS endpoint (`/protocol/openid-connect/certs`) | `KeycloakTenantStoreIT` (#70) |
| User endpoints return service-account users (`service-account-<clientId>`) too, without `serviceAccountClientId` set; the username prefix is the only signal | `KeycloakTenantUserStoreIT` (#79) |
| `POST /admin/realms/{realm}/users` returns 409 for a duplicate username and for a duplicate email (`duplicateEmailsAllowed=false` by default) | `KeycloakTenantUserStoreIT` (#79) |
| `PUT /admin/realms/{realm}/users/{id}` without `requiredActions` keeps the existing required actions (`UPDATE_PASSWORD` survives a profile update) | `KeycloakTenantUserStoreIT` (#79) |
| `POST /admin/realms/{realm}/roles` stores the role's `attributes`; `GET /roles/{name}` and `GET /roles?briefRepresentation=false` return them | `KeycloakTenantRoleStoreIT` (ADR-0008) |
| Deleting a realm role removes it from every user it was assigned to | `KeycloakTenantRoleStoreIT` (ADR-0008) |
| A user-profile violation on `POST`/`PUT /users` (e.g. `<` in `firstName`) returns 400 with `{"field": "<attribute>", "errorMessage": …}` | `KeycloakTenantUserStoreIT` (ADR-0009) |
| `PUT /users/{id}` with an email another user has returns 409 | `KeycloakTenantUserStoreIT` (ADR-0009) |
| RP-initiated logout honours only URIs in the client attribute `post.logout.redirect.uris` (multi-valued, joined with `##`); without it, or for any other URI, Keycloak shows a 400 "Invalid redirect uri" page | `EndUserOidcIT`, `KeycloakTenantClientStoreIT` (#95) |
| A logout request with a valid `id_token_hint` skips the "Do you want to log out?" confirmation page and redirects straight to the post-logout URI | `EndUserOidcIT` (#95) |
