package io.tech.siose.identityprovider.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.IdentityProviderApplication;
import io.tech.siose.identityprovider.keycloak.KeycloakContainers;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class BootstrapRunnerIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    @Test
    void bootstrapsKeycloakWithoutWebServerAndSecondRunSucceeds() {
        String baseUrl = KeycloakContainers.baseUrl(keycloak);
        String serviceAccountSecret = "runner-service-account-secret";
        String[] properties = {
            "bootstrap.keycloak-url=" + baseUrl,
            "bootstrap.admin-username=" + KeycloakContainers.BOOTSTRAP_USERNAME,
            "bootstrap.admin-password=" + KeycloakContainers.BOOTSTRAP_PASSWORD,
            "bootstrap.service-account-secret=" + serviceAccountSecret,
            "bootstrap.operator-username=platform-operator",
            "bootstrap.operator-temporary-password=TempOperatorPass1!"
        };

        try (ConfigurableApplicationContext firstRun = new SpringApplicationBuilder(IdentityProviderApplication.class)
                .profiles("bootstrap")
                .properties(properties)
                .run()) {
            assertThat(firstRun).isNotInstanceOf(WebApplicationContext.class);
            assertThat(firstRun.containsBean("bootstrapRunner")).isTrue();
        }

        RestClient client = RestClient.create(baseUrl);

        Map<?, ?> platformDiscovery = client.get()
                .uri("/realms/platform/.well-known/openid-configuration")
                .retrieve()
                .body(Map.class);
        assertThat(platformDiscovery).isNotNull();
        assertThat(platformDiscovery.get("issuer")).isEqualTo(baseUrl + "/realms/platform");

        MultiValueMap<String, String> saForm = new LinkedMultiValueMap<>();
        saForm.add("grant_type", "client_credentials");
        saForm.add("client_id", "identity-provider-admin");
        saForm.add("client_secret", serviceAccountSecret);
        Map<?, ?> saToken = client.post()
                .uri("/realms/master/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(saForm)
                .retrieve()
                .body(Map.class);
        assertThat(saToken).isNotNull();
        assertThat((String) saToken.get("access_token")).isNotBlank();

        MultiValueMap<String, String> bootstrapForm = new LinkedMultiValueMap<>();
        bootstrapForm.add("grant_type", "password");
        bootstrapForm.add("client_id", "admin-cli");
        bootstrapForm.add("username", KeycloakContainers.BOOTSTRAP_USERNAME);
        bootstrapForm.add("password", KeycloakContainers.BOOTSTRAP_PASSWORD);
        assertThatThrownBy(() -> client.post()
                        .uri("/realms/master/protocol/openid-connect/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(bootstrapForm)
                        .retrieve()
                        .toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.BadRequest.class)
                .hasMessageContaining("invalid_grant");

        // Second run: already bootstrapped, exits cleanly
        try (ConfigurableApplicationContext secondRun = new SpringApplicationBuilder(IdentityProviderApplication.class)
                .profiles("bootstrap")
                .properties(properties)
                .run()) {
            assertThat(secondRun).isNotInstanceOf(WebApplicationContext.class);
        }
    }

    @Test
    void failsFastWhenOperatorUsernameIsBlank() {
        String baseUrl = KeycloakContainers.baseUrl(keycloak);

        assertThatThrownBy(() -> new SpringApplicationBuilder(IdentityProviderApplication.class)
                        .profiles("bootstrap")
                        .properties(
                                "bootstrap.keycloak-url=" + baseUrl,
                                "bootstrap.admin-username=bootstrap",
                                "bootstrap.admin-password=bootstrap",
                                "bootstrap.service-account-secret=some-secret",
                                "bootstrap.operator-username=",
                                "bootstrap.operator-temporary-password=TempPass1!")
                        .run())
                .hasStackTraceContaining("operatorUsername");
    }
}
