package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Verifies the one password sign-in ADR-0002 allows: the bootstrap admin via {@code admin-cli}.
 */
@Testcontainers
@DisplayName("MasterTokenClient: bootstrap admin token (ADR-0002 step 1)")
class MasterTokenClientIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private MasterTokenClient client() {
        return new MasterTokenClient(RestClient.create(KeycloakContainers.baseUrl(keycloak)));
    }

    @Test
    @DisplayName("Valid bootstrap credentials yield a JWT access token")
    void obtainsJwtForValidBootstrapCredentials() {
        TokenResponse token =
                client().passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD);

        assertThat(token.accessToken()).isNotBlank();
        assertThat(token.expiresIn()).isPositive();
        assertThat(token.accessToken().split("\\.")).hasSize(3);
    }

    @Test
    @DisplayName("Wrong password fails with invalid_grant and the password never appears in the error (I10)")
    void rejectsWrongPasswordWithoutLeakingIt() {
        String wrongPassword = "wrong-bootstrap-secret";

        assertThatThrownBy(() -> client().passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, wrongPassword))
                .isInstanceOf(KeycloakTokenException.class)
                .hasMessageContaining("invalid_grant")
                .hasMessageNotContaining(wrongPassword);
    }
}
