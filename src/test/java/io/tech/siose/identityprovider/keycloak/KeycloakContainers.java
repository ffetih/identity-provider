package io.tech.siose.identityprovider.keycloak;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

public final class KeycloakContainers {

    public static final String BOOTSTRAP_USERNAME = "bootstrap";
    public static final String BOOTSTRAP_PASSWORD = "bootstrap";

    private static final DockerImageName IMAGE = DockerImageName.parse("quay.io/keycloak/keycloak:26.8.2");
    private static final Path THEME_DIR = Path.of("themes/identity-provider").toAbsolutePath();

    private KeycloakContainers() {}

    public static GenericContainer<?> newKeycloak() {
        if (!Files.isDirectory(THEME_DIR)) {
            throw new IllegalStateException("Custom login theme directory not found at " + THEME_DIR);
        }
        return new GenericContainer<>(IMAGE)
                .withCommand("start-dev")
                .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", BOOTSTRAP_USERNAME)
                .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", BOOTSTRAP_PASSWORD)
                .withEnv("KC_HEALTH_ENABLED", "true")
                .withCopyFileToContainer(MountableFile.forHostPath(THEME_DIR), "/opt/keycloak/themes/identity-provider")
                .withExposedPorts(8080, 9000)
                .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));
    }

    public static String baseUrl(GenericContainer<?> keycloak) {
        return "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);
    }
}
