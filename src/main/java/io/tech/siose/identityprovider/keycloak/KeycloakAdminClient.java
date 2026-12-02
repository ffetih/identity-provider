package io.tech.siose.identityprovider.keycloak;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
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
}
