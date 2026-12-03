package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Smoke test for the shared Keycloak test container: pinned image, {@code start-dev}, health wait.
 */
@Testcontainers
@DisplayName("Keycloak test container")
class KeycloakContainerIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    @Test
    @DisplayName("Master realm publishes an OIDC discovery document with the expected issuer")
    void masterRealmPublishesDiscoveryDocument() {
        String baseUrl = "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);

        Map<?, ?> discovery = RestClient.create(baseUrl)
                .get()
                .uri("/realms/master/.well-known/openid-configuration")
                .retrieve()
                .body(Map.class);

        assertThat(discovery.get("issuer")).isEqualTo(baseUrl + "/realms/master");
    }
}
