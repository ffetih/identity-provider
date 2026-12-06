package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ConnectException;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.web.client.ResourceAccessException;

/**
 * Unit tests of the facade's Admin API token supplier (ADR-0009): an unreachable token endpoint is
 * "unavailable" (503); a refused or missing token is a token error (502).
 */
@DisplayName("Admin API token supplier: unreachable vs refused token endpoint (ADR-0009)")
class KeycloakAdminTokenSupplierTest {

    private static final OAuth2AuthorizeRequest REQUEST = OAuth2AuthorizeRequest.withClientRegistrationId(
                    KeycloakAdminConfiguration.CLIENT_REGISTRATION_ID)
            .principal(KeycloakAdminConfiguration.PRINCIPAL_NAME)
            .build();

    @Test
    @DisplayName("An I/O failure behind the OAuth2 error becomes KeycloakUnavailableException")
    void ioFailureBecomesUnavailable() {
        OAuth2AuthorizedClientManager manager = request -> {
            throw new OAuth2AuthorizationException(
                    new OAuth2Error("invalid_token_response"),
                    new ResourceAccessException("I/O error on POST", new ConnectException("Connection refused")));
        };
        Supplier<String> supplier = KeycloakAdminConfiguration.accessTokenSupplier(manager, REQUEST);

        assertThatThrownBy(supplier::get).isInstanceOf(KeycloakUnavailableException.class);
    }

    @Test
    @DisplayName("A refused client (no I/O failure) stays KeycloakTokenException")
    void refusedClientStaysTokenException() {
        OAuth2AuthorizedClientManager manager = request -> {
            throw new OAuth2AuthorizationException(new OAuth2Error("unauthorized_client"));
        };
        Supplier<String> supplier = KeycloakAdminConfiguration.accessTokenSupplier(manager, REQUEST);

        assertThatThrownBy(supplier::get).isExactlyInstanceOf(KeycloakTokenException.class);
    }

    @Test
    @DisplayName("No authorized client at all is a KeycloakTokenException")
    void missingClientIsTokenException() {
        Supplier<String> supplier = KeycloakAdminConfiguration.accessTokenSupplier(request -> null, REQUEST);

        assertThatThrownBy(supplier::get).isExactlyInstanceOf(KeycloakTokenException.class);
    }
}
