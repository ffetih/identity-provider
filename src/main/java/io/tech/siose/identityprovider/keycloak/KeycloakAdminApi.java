package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

class KeycloakAdminApi {

    private static final Logger log = LoggerFactory.getLogger(KeycloakAdminApi.class);
    private static final Pattern ERROR_FIELD = Pattern.compile("\"field\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ERROR_KEY =
            Pattern.compile("\"(?:errorMessage|error)\"\\s*:\\s*\"([A-Za-z0-9 ._-]{1,80})\"");

    private final RestClient restClient;

    KeycloakAdminApi(RestClient restClient, Supplier<String> accessTokenSupplier) {
        Objects.requireNonNull(restClient, "restClient must not be null");
        Objects.requireNonNull(accessTokenSupplier, "accessTokenSupplier must not be null");
        this.restClient = restClient
                .mutate()
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().setBearerAuth(accessTokenSupplier.get());
                    try {
                        return execution.execute(request, body);
                    } catch (IOException ex) {
                        // Connection refused, timeout, DNS: Keycloak gave no answer at all (503, ADR-0009).
                        String operation =
                                request.getMethod() + " " + request.getURI().getPath();
                        throw new KeycloakUnavailableException(operation + " failed: Keycloak unreachable", ex);
                    }
                })
                .defaultStatusHandler(
                        HttpStatusCode::isError,
                        (req, res) -> throwAdminError(
                                req.getMethod() + " " + req.getURI().getPath(), res))
                .build();
    }

    KeycloakAdminApi(RestClient restClient, String accessToken) {
        this(restClient, () -> requireNotBlank(accessToken, "accessToken"));
    }

    // 400 and 409 get their own types so stores can map them to domain errors (ADR-0009);
    // everything else stays a generic KeycloakAdminException (502).
    //
    // The message keeps the status and Keycloak's error key, never the body: Keycloak echoes rejected
    // values (an e-mail address, a name) in its error parameters, and these messages end up in error
    // logs (ADR-0016, data minimisation).
    private static void throwAdminError(String operation, ClientHttpResponse response) throws IOException {
        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        int status = response.getStatusCode().value();
        String key = errorKey(body);
        String message = operation + " failed (HTTP " + status + ")" + (key == null ? "" : ": " + key);
        if (status == 400) {
            throw new KeycloakBadRequestException(message, errorField(body));
        }
        if (status == 409) {
            throw new KeycloakConflictException(message);
        }
        throw new KeycloakAdminException(message);
    }

    // Keycloak's error body for a user-profile violation looks like
    // {"field":"firstName","errorMessage":"error-person-name-invalid-character",...}.
    static String errorField(String body) {
        if (body == null) {
            return null;
        }
        Matcher matcher = ERROR_FIELD.matcher(body);
        return matcher.find() ? matcher.group(1) : null;
    }

    // Keycloak's error key, e.g. "error-invalid-email" or "User exists with same username": a fixed
    // text without the rejected value. Anything longer or with other characters is left out.
    static String errorKey(String body) {
        if (body == null) {
            return null;
        }
        Matcher matcher = ERROR_KEY.matcher(body);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String requireNotBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    Optional<RealmRepresentation> findRealm(String realmName) {
        requireNotBlank(realmName, "realmName");

        return restClient.get().uri("/admin/realms/{realm}", realmName).exchange((req, res) -> {
            if (res.getStatusCode().value() == 404) {
                return Optional.<RealmRepresentation>empty();
            }
            if (res.getStatusCode().isError()) {
                throwAdminError("Find realm", res);
            }
            return Optional.ofNullable(res.bodyTo(RealmRepresentation.class));
        });
    }

    RealmRepresentation ensureRealm(String realmName) {
        requireNotBlank(realmName, "realmName");

        Optional<RealmRepresentation> existing = findRealm(realmName);
        if (existing.isPresent()) {
            return existing.get();
        }
        createRealm(realmName);
        return findRealm(realmName)
                .orElseThrow(() -> new KeycloakAdminException("Realm '" + realmName + "' not found after create"));
    }

    // Merges one attribute into the realm's existing map: Keycloak replaces the whole map on PUT.
    void ensureRealmAttribute(String realmName, String key, String value) {
        requireNotBlank(realmName, "realmName");
        requireNotBlank(key, "key");
        requireNotBlank(value, "value");

        RealmRepresentation realm = findRealm(realmName)
                .orElseThrow(() -> new KeycloakAdminException("Realm '" + realmName + "' not found"));
        if (value.equals(realm.attributes().get(key))) {
            return;
        }
        Map<String, String> merged = new HashMap<>(realm.attributes());
        merged.put(key, value);
        updateRealm(realmName, realm.enabled(), merged);
    }

    void createRealm(String realmName) {
        createRealm(realmName, true, Map.of());
    }

    void createRealm(String realmName, boolean enabled, Map<String, String> attributes) {
        createRealm(realmName, null, enabled, attributes);
    }

    void createRealm(String realmName, String displayName, boolean enabled, Map<String, String> attributes) {
        requireNotBlank(realmName, "realmName");
        Map<String, String> safeAttributes = attributes == null ? Map.of() : Map.copyOf(attributes);

        restClient
                .post()
                .uri("/admin/realms")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateRealmPayload(realmName, displayName, enabled, safeAttributes))
                .retrieve()
                .toBodilessEntity();
    }

    Optional<RoleRepresentation> findRealmRole(String realm, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        return restClient
                .get()
                .uri("/admin/realms/{realm}/roles/{roleName}", realm, roleName)
                .exchange((req, res) -> {
                    if (res.getStatusCode().value() == 404) {
                        return Optional.<RoleRepresentation>empty();
                    }
                    if (res.getStatusCode().isError()) {
                        throwAdminError("Find realm role", res);
                    }
                    return Optional.ofNullable(res.bodyTo(RoleRepresentation.class));
                });
    }

    RoleRepresentation ensureRealmRole(String realm, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        Optional<RoleRepresentation> existing = findRealmRole(realm, roleName);
        if (existing.isPresent()) {
            return existing.get();
        }

        restClient
                .post()
                .uri("/admin/realms/{realm}/roles", realm)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateRolePayload(roleName))
                .retrieve()
                .toBodilessEntity();

        return findRealmRole(realm, roleName)
                .orElseThrow(() -> new KeycloakAdminException(
                        "Realm role '" + roleName + "' not found after create in realm '" + realm + "'"));
    }

    // briefRepresentation=false is needed for attributes; without first/max Keycloak returns all roles.
    List<RoleRepresentation> listRealmRoles(String realm) {
        requireNotBlank(realm, "realm");

        RoleRepresentation[] roles = restClient
                .get()
                .uri("/admin/realms/{realm}/roles?briefRepresentation=false", realm)
                .retrieve()
                .body(RoleRepresentation[].class);

        return roles == null ? List.of() : List.of(roles);
    }

    RoleRepresentation createRealmRole(
            String realm, String roleName, String description, Map<String, List<String>> attributes) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        restClient
                .post()
                .uri("/admin/realms/{realm}/roles", realm)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateTenantRolePayload(roleName, description, attributes))
                .exchange((req, res) -> {
                    if (res.getStatusCode().value() == 409) {
                        throw new KeycloakConflictException(
                                "Realm role '" + roleName + "' already exists in realm '" + realm + "'");
                    }
                    if (res.getStatusCode().isError()) {
                        throwAdminError("POST /admin/realms/" + realm + "/roles", res);
                    }
                    return null;
                });

        return findRealmRole(realm, roleName)
                .orElseThrow(() -> new KeycloakAdminException(
                        "Realm role '" + roleName + "' not found after create in realm '" + realm + "'"));
    }

    void deleteRealmRole(String realm, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        restClient
                .delete()
                .uri("/admin/realms/{realm}/roles/{roleName}", realm, roleName)
                .retrieve()
                .toBodilessEntity();
    }

    Optional<UserRepresentation> findUserByUsername(String realm, String username) {
        requireNotBlank(realm, "realm");
        requireNotBlank(username, "username");

        UserRepresentation[] users = restClient
                .get()
                .uri("/admin/realms/{realm}/users?username={username}&exact=true", realm, username)
                .retrieve()
                .body(UserRepresentation[].class);

        if (users == null) {
            return Optional.empty();
        }
        return Arrays.stream(users)
                .filter(user -> username.equalsIgnoreCase(user.username()))
                .findFirst();
    }

    // Creates the user with a temporary password (causing Keycloak to add UPDATE_PASSWORD to
    // requiredActions). If the user already exists, leaves the account and its password untouched
    // so re-running bootstrap never resets an operator's changed password.
    UserRepresentation ensureUserWithTemporaryPassword(String realm, String username, String temporaryPassword) {
        requireNotBlank(realm, "realm");
        requireNotBlank(username, "username");
        requireNotBlank(temporaryPassword, "temporaryPassword");

        Optional<UserRepresentation> existing = findUserByUsername(realm, username);
        if (existing.isPresent()) {
            return existing.get();
        }

        CreateUserPayload payload = new CreateUserPayload(
                username, true, List.of(new CredentialPayload("password", temporaryPassword, true)));

        restClient
                .post()
                .uri("/admin/realms/{realm}/users", realm)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();

        return findUserByUsername(realm, username)
                .orElseThrow(() -> new KeycloakAdminException(
                        "User '" + username + "' not found after create in realm '" + realm + "'"));
    }

    // Keycloak treats assigning an already-mapped realm role as a 204 No Content no-op
    // (verified by the double calls in KeycloakAdminApiIT).
    void ensureUserRealmRole(String realm, String userId, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");
        requireNotBlank(roleName, "roleName");

        RoleRepresentation role = findRealmRole(realm, roleName)
                .orElseThrow(() ->
                        new KeycloakAdminException("Realm role '" + roleName + "' not found in realm '" + realm + "'"));

        restClient
                .post()
                .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of(role))
                .retrieve()
                .toBodilessEntity();
    }

    void addUserRealmRole(String realm, String userId, RoleRepresentation role) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");
        Objects.requireNonNull(role, "role must not be null");

        restClient
                .post()
                .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of(new RoleMappingPayload(role.id(), role.name())))
                .retrieve()
                .toBodilessEntity();
    }

    void removeUserRealmRole(String realm, String userId, RoleRepresentation role) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");
        Objects.requireNonNull(role, "role must not be null");

        restClient
                .method(HttpMethod.DELETE)
                .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of(new RoleMappingPayload(role.id(), role.name())))
                .retrieve()
                .toBodilessEntity();
    }

    List<RoleRepresentation> userRealmRoles(String realm, String userId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");

        RoleRepresentation[] roles = restClient
                .get()
                .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
                .retrieve()
                .body(RoleRepresentation[].class);

        return roles == null ? List.of() : List.of(roles);
    }

    Optional<ClientRepresentation> findClient(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        ClientRepresentation[] clients = restClient
                .get()
                .uri("/admin/realms/{realm}/clients?clientId={clientId}", realm, clientId)
                .retrieve()
                .body(ClientRepresentation[].class);

        if (clients == null) {
            return Optional.empty();
        }
        return Arrays.stream(clients)
                .filter(client -> clientId.equals(client.clientId()))
                .findFirst();
    }

    ClientRepresentation ensureServiceAccountClient(String realm, String clientId, String clientSecret) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(clientSecret, "clientSecret");

        ServiceAccountClientPayload payload = new ServiceAccountClientPayload(
                clientId, "openid-connect", true, false, "client-secret", clientSecret, true, false, false, false);

        Optional<ClientRepresentation> existing = findClient(realm, clientId);
        if (existing.isEmpty()) {
            restClient
                    .post()
                    .uri("/admin/realms/{realm}/clients", realm)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } else {
            restClient
                    .put()
                    .uri(
                            "/admin/realms/{realm}/clients/{id}",
                            realm,
                            existing.get().id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        }

        return findClient(realm, clientId)
                .orElseThrow(() -> new KeycloakAdminException(
                        "Client '" + clientId + "' not found after ensure in realm '" + realm + "'"));
    }

    void ensureServiceAccountRealmRole(String realm, String clientId, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(roleName, "roleName");

        UserRepresentation user = serviceAccountUser(realm, clientId);
        ensureUserRealmRole(realm, user.id(), roleName);
    }

    List<RoleRepresentation> serviceAccountRealmRoles(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        UserRepresentation user = serviceAccountUser(realm, clientId);
        return userRealmRoles(realm, user.id());
    }

    // Keycloak 26.8.2 rejects POST /admin/realms with HTTP 401 Unauthorized
    // ({"error":"HTTP 401 Unauthorized"}) before role checks unless the service-account
    // client has the built-in "kc-admin-api" client scope, which adds the scope and
    // Admin API audience to issued tokens. PUT .../default-client-scopes/{scopeId} is
    // idempotent (204 No Content).
    void ensureDefaultClientScope(String realm, String clientId, String scopeName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(scopeName, "scopeName");

        ClientRepresentation client = findClient(realm, clientId)
                .orElseThrow(() ->
                        new KeycloakAdminException("Client '" + clientId + "' not found in realm '" + realm + "'"));
        KeycloakClientScope scope = findClientScope(realm, scopeName);

        restClient
                .put()
                .uri(
                        "/admin/realms/{realm}/clients/{clientId}/default-client-scopes/{scopeId}",
                        realm,
                        client.id(),
                        scope.id())
                .retrieve()
                .toBodilessEntity();
    }

    void deleteUser(String realm, String userId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");

        restClient
                .delete()
                .uri("/admin/realms/{realm}/users/{userId}", realm, userId)
                .retrieve()
                .toBodilessEntity();
    }

    // Without query parameters, Keycloak returns only human users (excluding service-account users).
    List<UserRepresentation> listUsers(String realm) {
        return listUsers(realm, null);
    }

    List<UserRepresentation> listUsers(String realm, String search) {
        requireNotBlank(realm, "realm");

        UserRepresentation[] users = (search == null || search.isBlank())
                ? restClient
                        .get()
                        .uri("/admin/realms/{realm}/users", realm)
                        .retrieve()
                        .body(UserRepresentation[].class)
                : restClient
                        .get()
                        .uri("/admin/realms/{realm}/users?search={search}", realm, search)
                        .retrieve()
                        .body(UserRepresentation[].class);

        return users == null ? List.of() : List.of(users);
    }

    Optional<UserRepresentation> findUserById(String realm, String userId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");

        return restClient
                .get()
                .uri("/admin/realms/{realm}/users/{userId}", realm, userId)
                .exchange((req, res) -> {
                    if (res.getStatusCode().value() == 404) {
                        return Optional.<UserRepresentation>empty();
                    }
                    if (res.getStatusCode().isError()) {
                        throwAdminError("Find user by id", res);
                    }
                    return Optional.ofNullable(res.bodyTo(UserRepresentation.class));
                });
    }

    UserRepresentation createUser(
            String realm, String username, String email, String firstName, String lastName, String temporaryPassword) {
        requireNotBlank(realm, "realm");
        requireNotBlank(username, "username");
        requireNotBlank(temporaryPassword, "temporaryPassword");

        CreateTenantUserPayload payload = new CreateTenantUserPayload(
                username,
                email,
                firstName,
                lastName,
                true,
                List.of(new CredentialPayload("password", temporaryPassword, true)));

        restClient
                .post()
                .uri("/admin/realms/{realm}/users", realm)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .exchange((req, res) -> {
                    if (res.getStatusCode().value() == 409) {
                        throw new KeycloakConflictException(
                                "User '" + username + "' already exists in realm '" + realm + "'");
                    }
                    if (res.getStatusCode().isError()) {
                        throwAdminError("POST /admin/realms/" + realm + "/users", res);
                    }
                    return null;
                });

        return findUserByUsername(realm, username)
                .orElseThrow(() -> new KeycloakAdminException(
                        "User '" + username + "' not found after create in realm '" + realm + "'"));
    }

    UserRepresentation updateUser(
            String realm, String userId, String email, String firstName, String lastName, boolean enabled) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");

        restClient
                .put()
                .uri("/admin/realms/{realm}/users/{userId}", realm, userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateTenantUserPayload(email, firstName, lastName, enabled))
                .retrieve()
                .toBodilessEntity();

        return findUserById(realm, userId)
                .orElseThrow(() -> new KeycloakAdminException(
                        "User '" + userId + "' not found after update in realm '" + realm + "'"));
    }

    void resetUserPassword(String realm, String userId, String temporaryPassword) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");
        requireNotBlank(temporaryPassword, "temporaryPassword");

        restClient
                .put()
                .uri("/admin/realms/{realm}/users/{userId}/reset-password", realm, userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CredentialPayload("password", temporaryPassword, true))
                .retrieve()
                .toBodilessEntity();
    }

    // Keycloak's RealmsAdminResource.getRealms() calls throwIfEmpty(realms, new ForbiddenException()),
    // returning 403 instead of [] when a least-privilege service account has not created any realms yet.
    // Auth errors (bad secret, missing kc-admin-api) still return 401 and throw KeycloakAdminException.
    List<RealmRepresentation> listRealms() {
        return restClient.get().uri("/admin/realms").exchange((req, res) -> {
            if (res.getStatusCode().value() == 403) {
                log.warn("GET /admin/realms returned 403; treating as empty tenant list "
                        + "(expected before first tenant is onboarded, but indistinguishable from permission loss)");
                return List.of();
            }
            if (res.getStatusCode().isError()) {
                throwAdminError("GET /admin/realms", res);
            }
            RealmRepresentation[] realms = res.bodyTo(RealmRepresentation[].class);
            return realms == null ? List.of() : List.of(realms);
        });
    }

    ClientRepresentation ensureDeviceClient(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        DeviceClientPayload payload = new DeviceClientPayload(
                clientId,
                "openid-connect",
                true,
                true,
                false,
                false,
                false,
                false,
                Map.of("oauth2.device.authorization.grant.enabled", "true"));

        Optional<ClientRepresentation> existing = findClient(realm, clientId);
        if (existing.isEmpty()) {
            restClient
                    .post()
                    .uri("/admin/realms/{realm}/clients", realm)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } else {
            restClient
                    .put()
                    .uri(
                            "/admin/realms/{realm}/clients/{id}",
                            realm,
                            existing.get().id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        }

        return findClient(realm, clientId)
                .orElseThrow(() -> new KeycloakAdminException(
                        "Client '" + clientId + "' not found after ensure in realm '" + realm + "'"));
    }

    List<ProtocolMapperRepresentation> listProtocolMappers(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        ClientRepresentation client = findClient(realm, clientId)
                .orElseThrow(() ->
                        new KeycloakAdminException("Client '" + clientId + "' not found in realm '" + realm + "'"));

        ProtocolMapperRepresentation[] mappers = restClient
                .get()
                .uri("/admin/realms/{realm}/clients/{id}/protocol-mappers/models", realm, client.id())
                .retrieve()
                .body(ProtocolMapperRepresentation[].class);

        return mappers == null ? List.of() : List.of(mappers);
    }

    ProtocolMapperRepresentation ensureAudienceMapper(
            String realm, String clientId, String mapperName, String audience) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(mapperName, "mapperName");
        requireNotBlank(audience, "audience");

        ClientRepresentation client = findClient(realm, clientId)
                .orElseThrow(() ->
                        new KeycloakAdminException("Client '" + clientId + "' not found in realm '" + realm + "'"));

        Map<String, String> desiredConfig = Map.of(
                "included.custom.audience", audience,
                "access.token.claim", "true",
                "id.token.claim", "false");

        Optional<ProtocolMapperRepresentation> existing = listProtocolMappers(realm, clientId).stream()
                .filter(mapper -> mapperName.equals(mapper.name()))
                .findFirst();

        if (existing.isEmpty()) {
            CreateProtocolMapperPayload payload = new CreateProtocolMapperPayload(
                    mapperName, "openid-connect", "oidc-audience-mapper", desiredConfig);
            restClient
                    .post()
                    .uri("/admin/realms/{realm}/clients/{id}/protocol-mappers/models", realm, client.id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } else if (!existing.get().config().entrySet().containsAll(desiredConfig.entrySet())
                || !"oidc-audience-mapper".equals(existing.get().protocolMapper())
                || !"openid-connect".equals(existing.get().protocol())) {
            UpdateProtocolMapperPayload payload = new UpdateProtocolMapperPayload(
                    existing.get().id(), mapperName, "openid-connect", "oidc-audience-mapper", desiredConfig);
            restClient
                    .put()
                    .uri(
                            "/admin/realms/{realm}/clients/{clientId}/protocol-mappers/models/{mapperId}",
                            realm,
                            client.id(),
                            existing.get().id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } else {
            return existing.get();
        }

        return listProtocolMappers(realm, clientId).stream()
                .filter(mapper -> mapperName.equals(mapper.name()))
                .findFirst()
                .orElseThrow(() -> new KeycloakAdminException(
                        "Protocol mapper '" + mapperName + "' not found after ensure on client '" + clientId + "'"));
    }

    void updateRealmPolicies(
            String realmName, boolean bruteForceProtected, int accessTokenLifespan, String loginTheme) {
        requireNotBlank(realmName, "realmName");
        requireNotBlank(loginTheme, "loginTheme");

        restClient
                .put()
                .uri("/admin/realms/{realm}", realmName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateRealmPoliciesPayload(bruteForceProtected, accessTokenLifespan, loginTheme))
                .retrieve()
                .toBodilessEntity();
    }

    // Keycloak replaces custom attributes on PUT (pinned by KeycloakAdminApiIT); callers must pass
    // the full attribute map.
    void updateRealm(String realmName, boolean enabled, Map<String, String> attributes) {
        requireNotBlank(realmName, "realmName");
        Map<String, String> safeAttributes = attributes == null ? Map.of() : Map.copyOf(attributes);

        restClient
                .put()
                .uri("/admin/realms/{realm}", realmName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateRealmPayload(enabled, safeAttributes))
                .retrieve()
                .toBodilessEntity();
    }

    void updateRealmEnabled(String realmName, boolean enabled) {
        requireNotBlank(realmName, "realmName");

        restClient
                .put()
                .uri("/admin/realms/{realm}", realmName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateRealmEnabledPayload(enabled))
                .retrieve()
                .toBodilessEntity();
    }

    List<ClientRepresentation> listClients(String realm) {
        requireNotBlank(realm, "realm");

        ClientRepresentation[] clients = restClient
                .get()
                .uri("/admin/realms/{realm}/clients", realm)
                .retrieve()
                .body(ClientRepresentation[].class);

        return clients == null ? List.of() : List.of(clients);
    }

    ClientRepresentation createTenantClient(String realm, TenantClientPayload payload) {
        requireNotBlank(realm, "realm");
        Objects.requireNonNull(payload, "payload must not be null");

        restClient
                .post()
                .uri("/admin/realms/{realm}/clients", realm)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .exchange((req, res) -> {
                    if (res.getStatusCode().value() == 409) {
                        throw new KeycloakConflictException(
                                "Client '" + payload.clientId() + "' already exists in realm '" + realm + "'");
                    }
                    if (res.getStatusCode().isError()) {
                        throwAdminError("POST /admin/realms/" + realm + "/clients", res);
                    }
                    return null;
                });

        return findClient(realm, payload.clientId())
                .orElseThrow(() -> new KeycloakAdminException(
                        "Client '" + payload.clientId() + "' not found after create in realm '" + realm + "'"));
    }

    ClientRepresentation updateTenantClient(String realm, String internalId, TenantClientPayload payload) {
        requireNotBlank(realm, "realm");
        requireNotBlank(internalId, "internalId");
        Objects.requireNonNull(payload, "payload must not be null");

        restClient
                .put()
                .uri("/admin/realms/{realm}/clients/{id}", realm, internalId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();

        return findClient(realm, payload.clientId())
                .orElseThrow(() -> new KeycloakAdminException(
                        "Client '" + payload.clientId() + "' not found after update in realm '" + realm + "'"));
    }

    void deleteClient(String realm, String internalId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(internalId, "internalId");

        restClient
                .delete()
                .uri("/admin/realms/{realm}/clients/{id}", realm, internalId)
                .retrieve()
                .toBodilessEntity();
    }

    private UserRepresentation serviceAccountUser(String realm, String clientId) {
        ClientRepresentation client = findClient(realm, clientId)
                .orElseThrow(() ->
                        new KeycloakAdminException("Client '" + clientId + "' not found in realm '" + realm + "'"));

        UserRepresentation user = restClient
                .get()
                .uri("/admin/realms/{realm}/clients/{id}/service-account-user", realm, client.id())
                .retrieve()
                .body(UserRepresentation.class);

        if (user == null || user.id() == null || user.id().isBlank()) {
            throw new KeycloakAdminException(
                    "Service account user not found for client '" + clientId + "' in realm '" + realm + "'");
        }
        return user;
    }

    private KeycloakClientScope findClientScope(String realm, String scopeName) {
        KeycloakClientScope[] scopes = restClient
                .get()
                .uri("/admin/realms/{realm}/client-scopes", realm)
                .retrieve()
                .body(KeycloakClientScope[].class);

        if (scopes == null) {
            throw new KeycloakAdminException("Client scope '" + scopeName + "' not found in realm '" + realm + "'");
        }
        return Arrays.stream(scopes)
                .filter(scope -> scopeName.equals(scope.name()))
                .findFirst()
                .orElseThrow(() -> new KeycloakAdminException(
                        "Client scope '" + scopeName + "' not found in realm '" + realm + "'"));
    }

    private record ServiceAccountClientPayload(
            String clientId,
            String protocol,
            boolean enabled,
            boolean publicClient,
            String clientAuthenticatorType,
            String secret,
            boolean serviceAccountsEnabled,
            boolean standardFlowEnabled,
            boolean directAccessGrantsEnabled,
            boolean implicitFlowEnabled) {}

    private record CreateRealmPayload(
            String realm, String displayName, boolean enabled, Map<String, String> attributes) {}

    private record CreateRolePayload(String name) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record CreateTenantRolePayload(String name, String description, Map<String, List<String>> attributes) {}

    private record RoleMappingPayload(String id, String name) {}

    private record CreateUserPayload(String username, boolean enabled, List<CredentialPayload> credentials) {}

    // Package-private only so the I10 toString test can construct it.
    record CredentialPayload(String type, String value, boolean temporary) {

        @Override
        public String toString() {
            return "CredentialPayload[type=" + type + ", value=***, temporary=" + temporary + "]";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KeycloakClientScope(String id, String name) {}

    private record DeviceClientPayload(
            String clientId,
            String protocol,
            boolean enabled,
            boolean publicClient,
            boolean serviceAccountsEnabled,
            boolean standardFlowEnabled,
            boolean directAccessGrantsEnabled,
            boolean implicitFlowEnabled,
            Map<String, String> attributes) {}

    private record CreateProtocolMapperPayload(
            String name, String protocol, String protocolMapper, Map<String, String> config) {}

    private record UpdateProtocolMapperPayload(
            String id, String name, String protocol, String protocolMapper, Map<String, String> config) {}

    private record UpdateRealmPoliciesPayload(
            boolean bruteForceProtected, int accessTokenLifespan, String loginTheme) {}

    private record UpdateRealmPayload(boolean enabled, Map<String, String> attributes) {}

    private record UpdateRealmEnabledPayload(boolean enabled) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record CreateTenantUserPayload(
            String username,
            String email,
            String firstName,
            String lastName,
            boolean enabled,
            List<CredentialPayload> credentials) {}

    private record UpdateTenantUserPayload(String email, String firstName, String lastName, boolean enabled) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TenantClientPayload(
            String clientId,
            String name,
            String protocol,
            boolean enabled,
            boolean publicClient,
            String clientAuthenticatorType,
            String secret,
            boolean serviceAccountsEnabled,
            boolean standardFlowEnabled,
            boolean directAccessGrantsEnabled,
            boolean implicitFlowEnabled,
            List<String> redirectUris,
            List<String> webOrigins,
            Map<String, String> attributes) {}
}
