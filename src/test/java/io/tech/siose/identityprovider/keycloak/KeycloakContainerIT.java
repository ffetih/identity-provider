package io.tech.siose.identityprovider;

import io.tech.siose.identityprovider.support.KeycloakContainers;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class KeycloakContainerIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    @Test
    void masterRealmPublishesDiscoveryDocument() {
        String baseUrl = "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);

        Map<?, ?> discovery = RestClient.create(baseUrl).get()
            .uri("/realms/master/.well-known/openid-configuration")
            .retrieve()
            .body(Map.class);

        assertThat(discovery.get("issuer")).isEqualTo(baseUrl + "/realms/master");
    }


}
