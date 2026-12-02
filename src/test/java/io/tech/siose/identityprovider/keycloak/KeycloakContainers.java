package io.tech.siose.identityprovider.keycloak;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

public final class KeycloakContainers {

    public static final String BOOTSTRAP_USERNAME = "bootstrap";
    public static final String BOOTSTRAP_PASSWORD = "bootstrap";

    private static final DockerImageName IMAGE = DockerImageName.parse("quay.io/keycloak/keycloak:26.8.2");

    private KeycloakContainers() {
    }

    public static GenericContainer<?> newKeycloak() {
        return new GenericContainer<>(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.2"))
            .withCommand("start-dev")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", BOOTSTRAP_USERNAME)
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", BOOTSTRAP_PASSWORD)
            .withEnv("KC_HEALTH_ENABLED", "true")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000)
                .withStartupTimeout(Duration.ofMinutes(2)));
    }

    public static String baseUrl(GenericContainer<?> keycloak) {
        return "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);
    }
}
