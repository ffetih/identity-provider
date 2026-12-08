package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Verifies the facade's runtime service-account token: Spring OAuth2 client credentials,
 * token caching despite master's 60 s token lifetime, and least privilege at runtime.
 */
@SpringBootTest
@Testcontainers
@DisplayName("Runtime KeycloakAdminApi bean with OAuth2 client credentials")
class KeycloakAdminConfigurationIT {

    // Includes +, /, = characters like `openssl rand -base64 32` to verify Basic-auth encoding
    private static final String SERVICE_ACCOUNT_SECRET = "runtime+secret/with=base64chars";

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    @Autowired
    private KeycloakAdminApi keycloakAdminApi;

    @Autowired
    private OAuth2AuthorizedClientService authorizedClientService;

    @Autowired
    private MeterRegistry meterRegistry;

    @DynamicPropertySource
    static void keycloakProperties(DynamicPropertyRegistry registry) {
        registry.add("identity-provider.keycloak.base-url", () -> KeycloakContainers.baseUrl(keycloak));
        registry.add(
                "spring.security.oauth2.client.registration.keycloak-admin.client-secret",
                () -> SERVICE_ACCOUNT_SECRET);
    }

    @BeforeAll
    static void bootstrapKeycloak() {
        RestClient restClient = RestClient.create(KeycloakContainers.baseUrl(keycloak));
        new KeycloakBootstrap(restClient)
                .run(new BootstrapCredentials(
                        KeycloakContainers.BOOTSTRAP_USERNAME,
                        KeycloakContainers.BOOTSTRAP_PASSWORD,
                        SERVICE_ACCOUNT_SECRET,
                        "platform-operator",
                        "TempOperatorPass1!"));
    }

    @Test
    @DisplayName("Creates and lists realms while reusing one cached service-account token")
    void createsAndListsRealmsWhileReusingCachedServiceAccountToken() {
        assertThat(keycloakAdminApi.listRealms()).isEmpty();

        String firstToken = cachedAccessToken();
        assertThat(firstToken).isNotBlank();

        keycloakAdminApi.createRealm("tenant-runtime", true, Map.of("identity-provider.tenant", "true"));
        ClientRepresentation client =
                keycloakAdminApi.ensureServiceAccountClient("tenant-runtime", "tenant-mgmt", "tenant-mgmt-secret");
        assertThat(client.clientId()).isEqualTo("tenant-mgmt");

        List<RealmRepresentation> realms = keycloakAdminApi.listRealms();
        assertThat(realms).extracting(RealmRepresentation::realm).containsExactly("tenant-runtime");

        // Proves Spring's OAuth2AuthorizedClientManager cached and reused the same 60s token
        assertThat(cachedAccessToken()).isEqualTo(firstToken);
    }

    @Test
    @DisplayName("Runtime service account cannot read master or platform realms (403)")
    void cannotReadMasterOrPlatformRealms() {
        assertThatThrownBy(() -> keycloakAdminApi.findClient(
                        KeycloakBootstrap.MASTER_REALM, KeycloakBootstrap.SERVICE_ACCOUNT_CLIENT_ID))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");

        assertThatThrownBy(() -> keycloakAdminApi.findClient(
                        KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_CLI_CLIENT_ID))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");
    }

    @Test
    @DisplayName("Admin API calls are timed per URI template, never per realm name (ADR-0017)")
    void adminApiCallsAreTimedPerUriTemplate() {
        assertThatThrownBy(() -> keycloakAdminApi.findClient(
                        KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_CLI_CLIENT_ID))
                .isInstanceOf(KeycloakAdminException.class);

        List<String> adminUris = meterRegistry.find("http.client.requests").timers().stream()
                .map(timer -> timer.getId().getTag("uri"))
                .filter(uri -> uri != null && uri.contains("/admin/realms"))
                .toList();
        assertThat(adminUris).isNotEmpty().anyMatch(uri -> uri.contains("{realm}"));
        assertThat(adminUris)
                .noneMatch(uri -> uri.contains("/" + KeycloakBootstrap.PLATFORM_REALM))
                .noneMatch(uri -> uri.contains("tenant-runtime"));
    }

    private String cachedAccessToken() {
        OAuth2AuthorizedClient client = authorizedClientService.loadAuthorizedClient(
                KeycloakAdminConfiguration.CLIENT_REGISTRATION_ID, KeycloakAdminConfiguration.PRINCIPAL_NAME);
        assertThat(client).isNotNull();
        return client.getAccessToken().getTokenValue();
    }
}
