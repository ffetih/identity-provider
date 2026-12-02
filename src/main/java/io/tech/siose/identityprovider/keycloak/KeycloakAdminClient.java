package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

class KeycloakAdminClient {

    private final RestClient restClient;
    private final Supplier<String> accessTokenSupplier;

    KeycloakAdminClient(RestClient restClient, Supplier<String> accessTokenSupplier) {
        this.restClient = Objects.requireNonNull(restClient, "restClient must not be null");
        this.accessTokenSupplier = Objects.requireNonNull(accessTokenSupplier, "accessTokenSupplier must not be null");
    }

    KeycloakAdminClient(RestClient restClient, String accessToken) {
        this(restClient, () -> requireNotBlank(accessToken, "accessToken"));
    }

    private static void throwAdminError(String operation, ClientHttpResponse response) throws IOException {
        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        throw new KeycloakAdminException(
            operation + " failed (HTTP " + response.getStatusCode().value() + "): " + body
        );
    }

    private static String requireNotBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    Optional<KeycloakRealm> findRealm(String realmName) {
        requireNotBlank(realmName, "realmName");

        return restClient.get()
            .uri("/admin/realms/{realm}", realmName)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .exchange((req, res) -> {
                if (res.getStatusCode().value() == 404) {
                    return Optional.<KeycloakRealm>empty();
                }
                if (res.getStatusCode().isError()) {
                    throwAdminError("Find realm", res);
                }
                return Optional.ofNullable(res.bodyTo(KeycloakRealm.class));
            });
    }

    KeycloakRealm ensureRealm(String realmName) {
        requireNotBlank(realmName, "realmName");

        Optional<KeycloakRealm> existing = findRealm(realmName);
        if (existing.isPresent()) {
            return existing.get();
        }
        createRealm(realmName);
        return findRealm(realmName)
            .orElseThrow(() -> new KeycloakAdminException(
                "Realm '" + realmName + "' not found after create"
            ));
    }

    void createRealm(String realmName) {
        requireNotBlank(realmName, "realmName");

        restClient.post()
            .uri("/admin/realms")
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .contentType(MediaType.APPLICATION_JSON)
            .body(new CreateRealmPayload(realmName, true))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Create realm", res))
            .toBodilessEntity();
    }

    Optional<KeycloakRole> findRealmRole(String realm, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        return restClient.get()
            .uri("/admin/realms/{realm}/roles/{roleName}", realm, roleName)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .exchange((req, res) -> {
                if (res.getStatusCode().value() == 404) {
                    return Optional.<KeycloakRole>empty();
                }
                if (res.getStatusCode().isError()) {
                    throwAdminError("Find realm role", res);
                }
                return Optional.ofNullable(res.bodyTo(KeycloakRole.class));
            });
    }

    KeycloakRole ensureRealmRole(String realm, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(roleName, "roleName");

        Optional<KeycloakRole> existing = findRealmRole(realm, roleName);
        if (existing.isPresent()) {
            return existing.get();
        }

        restClient.post()
            .uri("/admin/realms/{realm}/roles", realm)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .contentType(MediaType.APPLICATION_JSON)
            .body(new CreateRolePayload(roleName))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Create realm role", res))
            .toBodilessEntity();

        return findRealmRole(realm, roleName)
            .orElseThrow(() -> new KeycloakAdminException(
                "Realm role '" + roleName + "' not found after create in realm '" + realm + "'"
            ));
    }

    Optional<KeycloakUser> findUserByUsername(String realm, String username) {
        requireNotBlank(realm, "realm");
        requireNotBlank(username, "username");

        KeycloakUser[] users = restClient.get()
            .uri("/admin/realms/{realm}/users?username={username}&exact=true", realm, username)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Find user", res))
            .body(KeycloakUser[].class);

        if (users == null) {
            return Optional.empty();
        }
        return Arrays.stream(users)
            .filter(user -> username.equals(user.username()))
            .findFirst();
    }

    // Creates the user with a temporary password (causing Keycloak to add UPDATE_PASSWORD to
    // requiredActions). If the user already exists, leaves the account and its password untouched
    // so re-running bootstrap never resets an operator's changed password.
    KeycloakUser ensureUserWithTemporaryPassword(String realm, String username, String temporaryPassword) {
        requireNotBlank(realm, "realm");
        requireNotBlank(username, "username");
        requireNotBlank(temporaryPassword, "temporaryPassword");

        Optional<KeycloakUser> existing = findUserByUsername(realm, username);
        if (existing.isPresent()) {
            return existing.get();
        }

        CreateUserPayload payload = new CreateUserPayload(
            username,
            true,
            List.of(new CredentialPayload("password", temporaryPassword, true))
        );

        restClient.post()
            .uri("/admin/realms/{realm}/users", realm)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .contentType(MediaType.APPLICATION_JSON)
            .body(payload)
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Create user", res))
            .toBodilessEntity();

        return findUserByUsername(realm, username)
            .orElseThrow(() -> new KeycloakAdminException(
                "User '" + username + "' not found after create in realm '" + realm + "'"
            ));
    }

    // Keycloak treats assigning an already-mapped realm role as a 204 No Content no-op
    // (verified by the double calls in KeycloakAdminClientIT).
    void ensureUserRealmRole(String realm, String userId, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");
        requireNotBlank(roleName, "roleName");

        KeycloakRole role = findRealmRole(realm, roleName)
            .orElseThrow(() -> new KeycloakAdminException(
                "Realm role '" + roleName + "' not found in realm '" + realm + "'"
            ));

        restClient.post()
            .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .contentType(MediaType.APPLICATION_JSON)
            .body(List.of(role))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Assign realm role", res))
            .toBodilessEntity();
    }

    List<KeycloakRole> userRealmRoles(String realm, String userId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(userId, "userId");

        KeycloakRole[] roles = restClient.get()
            .uri("/admin/realms/{realm}/users/{userId}/role-mappings/realm", realm, userId)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("List realm roles", res))
            .body(KeycloakRole[].class);

        return roles == null ? List.of() : List.of(roles);
    }

    Optional<KeycloakClient> findClient(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        KeycloakClient[] clients = restClient.get()
            .uri("/admin/realms/{realm}/clients?clientId={clientId}", realm, clientId)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Find client", res))
            .body(KeycloakClient[].class);

        if (clients == null) {
            return Optional.empty();
        }
        return Arrays.stream(clients)
            .filter(client -> clientId.equals(client.clientId()))
            .findFirst();
    }

    KeycloakClient ensureServiceAccountClient(String realm, String clientId, String clientSecret) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(clientSecret, "clientSecret");

        ServiceAccountClientPayload payload = new ServiceAccountClientPayload(
            clientId,
            "openid-connect",
            true,
            false,
            "client-secret",
            clientSecret,
            true,
            false,
            false,
            false
        );

        Optional<KeycloakClient> existing = findClient(realm, clientId);
        if (existing.isEmpty()) {
            restClient.post()
                .uri("/admin/realms/{realm}/clients", realm)
                .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Create client", res))
                .toBodilessEntity();
        } else {
            restClient.put()
                .uri("/admin/realms/{realm}/clients/{id}", realm, existing.get().id())
                .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Update client", res))
                .toBodilessEntity();
        }

        return findClient(realm, clientId)
            .orElseThrow(() -> new KeycloakAdminException(
                "Client '" + clientId + "' not found after ensure in realm '" + realm + "'"
            ));
    }

    void ensureServiceAccountRealmRole(String realm, String clientId, String roleName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(roleName, "roleName");

        KeycloakUser user = serviceAccountUser(realm, clientId);
        ensureUserRealmRole(realm, user.id(), roleName);
    }

    List<KeycloakRole> serviceAccountRealmRoles(String realm, String clientId) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");

        KeycloakUser user = serviceAccountUser(realm, clientId);
        return userRealmRoles(realm, user.id());
    }

    // Keycloak 26.8.2 enforces RFC 9700 Admin API audience/scope checks: without the built-in
    // "kc-admin-api" client scope, custom service-account tokens fail on POST /admin/realms with
    // HTTP 401 Unauthorized ({"error":"HTTP 401 Unauthorized"}) before role checks even run.
    // Assigning it as a default scope adds the "kc-admin-api" scope and Admin API audience (aud)
    // to issued tokens. PUT .../default-client-scopes/{scopeId} is idempotent (204 No Content).
    void ensureDefaultClientScope(String realm, String clientId, String scopeName) {
        requireNotBlank(realm, "realm");
        requireNotBlank(clientId, "clientId");
        requireNotBlank(scopeName, "scopeName");

        KeycloakClient client = findClient(realm, clientId)
            .orElseThrow(() -> new KeycloakAdminException(
                "Client '" + clientId + "' not found in realm '" + realm + "'"
            ));
        KeycloakClientScope scope = findClientScope(realm, scopeName);

        restClient.put()
            .uri("/admin/realms/{realm}/clients/{clientId}/default-client-scopes/{scopeId}",
                realm, client.id(), scope.id())
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Assign default client scope", res))
            .toBodilessEntity();
    }

    private KeycloakUser serviceAccountUser(String realm, String clientId) {
        KeycloakClient client = findClient(realm, clientId)
            .orElseThrow(() -> new KeycloakAdminException(
                "Client '" + clientId + "' not found in realm '" + realm + "'"
            ));

        KeycloakUser user = restClient.get()
            .uri("/admin/realms/{realm}/clients/{id}/service-account-user", realm, client.id())
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("Find service account user", res))
            .body(KeycloakUser.class);

        if (user == null || user.id() == null || user.id().isBlank()) {
            throw new KeycloakAdminException(
                "Service account user not found for client '" + clientId + "' in realm '" + realm + "'"
            );
        }
        return user;
    }

    private KeycloakClientScope findClientScope(String realm, String scopeName) {
        KeycloakClientScope[] scopes = restClient.get()
            .uri("/admin/realms/{realm}/client-scopes", realm)
            .headers(headers -> headers.setBearerAuth(accessTokenSupplier.get()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> throwAdminError("List client scopes", res))
            .body(KeycloakClientScope[].class);

        if (scopes == null) {
            throw new KeycloakAdminException("Client scope '" + scopeName + "' not found in realm '" + realm + "'");
        }
        return Arrays.stream(scopes)
            .filter(scope -> scopeName.equals(scope.name()))
            .findFirst()
            .orElseThrow(() -> new KeycloakAdminException(
                "Client scope '" + scopeName + "' not found in realm '" + realm + "'"
            ));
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
        boolean implicitFlowEnabled
    ) {
    }

    private record CreateRealmPayload(String realm, boolean enabled) {
    }

    private record CreateRolePayload(String name) {
    }

    private record CreateUserPayload(String username, boolean enabled, List<CredentialPayload> credentials) {
    }

    private record CredentialPayload(String type, String value, boolean temporary) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KeycloakClientScope(String id, String name) {
    }
}
