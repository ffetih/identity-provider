package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Verifies ADR-0002 steps 1-6 against a real Keycloak, including invariant I4.
 */
@Testcontainers
@DisplayName("KeycloakBootstrap end to end (ADR-0002)")
class KeycloakBootstrapIT {

    // The operator's own door to the platform realm (ADR-0013), distinct from the container's URL.
    private static final String PLATFORM_FRONTEND_URL = "http://localhost:18180";

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    @Test
    @DisplayName("End state reached, no human user left in master (I4); second run is ALREADY_BOOTSTRAPPED")
    void bootstrapsKeycloakEnforcesI4AndSecondRunIsAlreadyBootstrapped() {
        RestClient restClient = RestClient.create(KeycloakContainers.baseUrl(keycloak));
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);

        // Test-only auditor service account so we can inspect master and platform
        // AFTER bootstrap deletes the bootstrap admin (neither bootstrap nor the
        // least-privilege facade client can read master once bootstrap completes).
        KeycloakAdminApi auditor = createTestAuditor(restClient, tokenClient);
        assertThat(auditor.listUsers(KeycloakBootstrap.MASTER_REALM))
                .extracting(UserRepresentation::username)
                .containsExactly(KeycloakContainers.BOOTSTRAP_USERNAME);

        BootstrapCredentials credentials = new BootstrapCredentials(
                KeycloakContainers.BOOTSTRAP_USERNAME,
                KeycloakContainers.BOOTSTRAP_PASSWORD,
                "bootstrap-service-account-secret",
                "platform-operator",
                "TempOperatorPass1!");

        KeycloakBootstrap bootstrap = new KeycloakBootstrap(restClient, PLATFORM_FRONTEND_URL + "/");

        // First run: executes steps 1–6
        assertThat(bootstrap.run(credentials)).isEqualTo(BootstrapResult.BOOTSTRAPPED);

        // Invariant I4: no human user remains in master, and bootstrap admin can no longer sign in
        assertThat(auditor.listUsers(KeycloakBootstrap.MASTER_REALM)).isEmpty();
        assertThatThrownBy(() -> tokenClient.passwordToken(
                        KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD))
                .isInstanceOf(KeycloakTokenException.class)
                .hasMessageContaining("invalid_grant");

        // Service account can authenticate, create/manage a tenant realm, and cannot touch master or platform
        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(
                restClient,
                () -> tokenClient
                        .clientCredentialsToken(
                                KeycloakBootstrap.SERVICE_ACCOUNT_CLIENT_ID, credentials.serviceAccountSecret())
                        .accessToken());
        serviceAccountAdmin.createRealm("tenant-smoke");
        assertThat(serviceAccountAdmin.findRealm("tenant-smoke")).isPresent();
        assertThatThrownBy(() -> serviceAccountAdmin.findClient(
                        KeycloakBootstrap.MASTER_REALM, KeycloakBootstrap.SERVICE_ACCOUNT_CLIENT_ID))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");
        assertThatThrownBy(() -> serviceAccountAdmin.findUserByUsername(
                        KeycloakBootstrap.PLATFORM_REALM, credentials.operatorUsername()))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");

        // Platform realm, operator role, and operator user with UPDATE_PASSWORD exist
        assertThat(auditor.findRealm(KeycloakBootstrap.PLATFORM_REALM)).isPresent();
        assertThat(auditor.findRealmRole(KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_ROLE))
                .isPresent();
        UserRepresentation operator = auditor.findUserByUsername(
                        KeycloakBootstrap.PLATFORM_REALM, credentials.operatorUsername())
                .orElseThrow();
        assertThat(operator.enabled()).isTrue();
        assertThat(operator.requiredActions()).contains("UPDATE_PASSWORD");
        assertThat(auditor.userRealmRoles(KeycloakBootstrap.PLATFORM_REALM, operator.id()))
                .extracting(RoleRepresentation::name)
                .contains(KeycloakBootstrap.OPERATOR_ROLE);
        // operator-cli device client and audience mapper exist in platform (ADR-0003)
        ClientRepresentation operatorCli = auditor.findClient(
                        KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_CLI_CLIENT_ID)
                .orElseThrow();
        assertThat(operatorCli.publicClient()).isTrue();
        assertThat(operatorCli.directAccessGrantsEnabled()).isFalse();
        assertThat(operatorCli.attributes()).containsEntry("oauth2.device.authorization.grant.enabled", "true");
        assertThat(auditor.listProtocolMappers(
                        KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_CLI_CLIENT_ID))
                .filteredOn(mapper -> KeycloakBootstrap.OPERATOR_API_AUDIENCE_MAPPER.equals(mapper.name()))
                .singleElement()
                .satisfies(mapper -> assertThat(mapper.config())
                        .containsEntry("included.custom.audience", KeycloakBootstrap.OPERATOR_API_AUDIENCE));

        // Platform realm uses the operator's frontend URL as issuer, independent of the request URL (ADR-0013)
        assertThat(auditor.findRealm(KeycloakBootstrap.PLATFORM_REALM)
                        .orElseThrow()
                        .attributes())
                .containsEntry(KeycloakBootstrap.FRONTEND_URL_ATTRIBUTE, PLATFORM_FRONTEND_URL);
        assertThat(restClient
                        .get()
                        .uri("/realms/{realm}/.well-known/openid-configuration", KeycloakBootstrap.PLATFORM_REALM)
                        .retrieve()
                        .body(Map.class))
                .containsEntry("issuer", PLATFORM_FRONTEND_URL + "/realms/" + KeycloakBootstrap.PLATFORM_REALM);

        // Second run: bootstrap admin is gone, service account still authenticates -> ALREADY_BOOTSTRAPPED
        assertThat(bootstrap.run(credentials)).isEqualTo(BootstrapResult.ALREADY_BOOTSTRAPPED);
        assertThat(auditor.listUsers(KeycloakBootstrap.MASTER_REALM)).isEmpty();
    }

    @Test
    @DisplayName("Fails clearly without leaking secrets when neither admin nor service account can sign in")
    void failsClearlyWhenNeitherBootstrapAdminNorServiceAccountCanAuthenticate() {
        RestClient restClient = RestClient.create(KeycloakContainers.baseUrl(keycloak));
        KeycloakBootstrap bootstrap = new KeycloakBootstrap(restClient);

        BootstrapCredentials badCredentials = new BootstrapCredentials(
                KeycloakContainers.BOOTSTRAP_USERNAME,
                "wrong-bootstrap-password",
                "wrong-service-account-secret",
                "platform-operator",
                "TempOperatorPass1!");

        assertThatThrownBy(() -> bootstrap.run(badCredentials))
                .isInstanceOf(KeycloakBootstrapException.class)
                .hasMessageContaining("invalid_grant")
                .hasMessageNotContaining("wrong-bootstrap-password")
                .hasMessageNotContaining("wrong-service-account-secret");
    }

    @Test
    @DisplayName("Rejects a platform frontend URL that is not an absolute http(s) URL")
    void rejectsRelativePlatformFrontendUrl() {
        RestClient restClient = RestClient.create(KeycloakContainers.baseUrl(keycloak));

        assertThatThrownBy(() -> new KeycloakBootstrap(restClient, "localhost:8180"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("platformFrontendUrl");
    }

    @Test
    @DisplayName("BootstrapCredentials.toString() never contains secrets (I10)")
    void credentialsToStringDoesNotLeakSecrets() {
        BootstrapCredentials credentials = new BootstrapCredentials(
                "bootstrap-admin",
                "super-secret-bootstrap-pass",
                "super-secret-sa-key",
                "platform-operator",
                "super-secret-temp-pass");

        assertThat(credentials.toString())
                .doesNotContain("super-secret-bootstrap-pass")
                .doesNotContain("super-secret-sa-key")
                .doesNotContain("super-secret-temp-pass");
    }

    private KeycloakAdminApi createTestAuditor(RestClient restClient, MasterTokenClient tokenClient) {
        String bootstrapToken = tokenClient
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(restClient, bootstrapToken);

        String auditorClientId = "it-master-auditor";
        String auditorSecret = "it-master-auditor-secret";
        bootstrapAdmin.ensureServiceAccountClient(KeycloakBootstrap.MASTER_REALM, auditorClientId, auditorSecret);
        bootstrapAdmin.ensureServiceAccountRealmRole(KeycloakBootstrap.MASTER_REALM, auditorClientId, "admin");
        bootstrapAdmin.ensureDefaultClientScope(
                KeycloakBootstrap.MASTER_REALM, auditorClientId, KeycloakBootstrap.ADMIN_API_SCOPE);

        return new KeycloakAdminApi(
                restClient,
                () -> tokenClient
                        .clientCredentialsToken(auditorClientId, auditorSecret)
                        .accessToken());
    }
}
