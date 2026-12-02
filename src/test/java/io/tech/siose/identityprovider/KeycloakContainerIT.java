package io.tech.siose.identityprovider;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class KeycloakContainerIT {

    @Container
    static GenericContainer<?> keycloak =
        new GenericContainer<>(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.2"))
            .withCommand("start-dev")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "bootstrap")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "bootstrap")
            .withEnv("KC_HEALTH_ENABLED", "true")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000)
                .withStartupTimeout(Duration.ofMinutes(2)));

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
