package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integration tests of the Keycloak Admin REST API adapter. Several tests also pin Keycloak
 * behaviour the platform relies on; see {@code docs/modules/reference/pages/keycloak-behaviour.adoc}.
 */
@Testcontainers
@DisplayName("KeycloakAdminApi against real Keycloak (ADR-0002, ADR-0003, ADR-0004)")
class KeycloakAdminApiIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private RestClient restClient() {
        return RestClient.create(KeycloakContainers.baseUrl(keycloak));
    }

    private KeycloakAdminApi adminClient(RestClient restClient) {
        String token = new MasterTokenClient(restClient)
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        return new KeycloakAdminApi(restClient, token);
    }

    @Test
    @DisplayName("Ensures the master service-account client; a second run changes nothing")
    void ensuresServiceAccountClientAndIsIdempotent() {
        RestClient restClient = restClient();
        KeycloakAdminApi admin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String secret = "bootstrap-service-account-secret-1";

        ClientRepresentation first = admin.ensureServiceAccountClient("master", "identity-provider-admin", secret);

        assertThat(first.id()).isNotBlank();
        assertThat(first.clientId()).isEqualTo("identity-provider-admin");
        assertThat(first.protocol()).isEqualTo("openid-connect");
        assertThat(first.enabled()).isTrue();
        assertThat(first.publicClient()).isFalse();
        assertThat(first.clientAuthenticatorType()).isEqualTo("client-secret");
        assertThat(first.serviceAccountsEnabled()).isTrue();
        assertThat(first.standardFlowEnabled()).isFalse();
        assertThat(first.directAccessGrantsEnabled()).isFalse();
        assertThat(first.implicitFlowEnabled()).isFalse();

        TokenResponse token = tokenClient.clientCredentialsToken("identity-provider-admin", secret);
        assertThat(token.accessToken().split("\\.")).hasSize(3);

        ClientRepresentation second = admin.ensureServiceAccountClient("master", "identity-provider-admin", secret);

        // Keycloak updates client.secret.creation.time on every PUT that includes a secret,
        // so compare every other field and attribute strictly.
        assertThat(second)
                .usingRecursiveComparison()
                .ignoringFields("attributes")
                .isEqualTo(first);
        assertThat(withoutKey(second.attributes(), "client.secret.creation.time"))
                .isEqualTo(withoutKey(first.attributes(), "client.secret.creation.time"));
    }

    @Test
    @DisplayName("Secret rotation: the new secret works, the old one fails without leaking it")
    void updatesExistingClientSecretInPlace() {
        RestClient restClient = restClient();
        KeycloakAdminApi admin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-rotate";
        String oldSecret = "old-service-account-secret";
        String newSecret = "new-service-account-secret";

        ClientRepresentation initial = admin.ensureServiceAccountClient("master", clientId, oldSecret);
        ClientRepresentation updated = admin.ensureServiceAccountClient("master", clientId, newSecret);

        assertThat(updated.id()).isEqualTo(initial.id());
        assertThat(tokenClient.clientCredentialsToken(clientId, newSecret).accessToken())
                .isNotBlank();
        assertThatThrownBy(() -> tokenClient.clientCredentialsToken(clientId, oldSecret))
                .isInstanceOf(KeycloakTokenException.class)
                .hasMessageNotContaining(oldSecret);
    }

    @Test
    @DisplayName("create-realm is enough to administer own realms; master and other realms give 403")
    void grantsCreateRealmAsLeastPrivilegeRole() {
        RestClient restClient = restClient();
        KeycloakAdminApi bootstrapAdmin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-role-test";
        String secret = "service-account-role-secret";

        bootstrapAdmin.ensureServiceAccountClient("master", clientId, secret);

        // Idempotent: granting the same role twice succeeds with no duplicate
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");

        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");
        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");

        assertThat(bootstrapAdmin.serviceAccountRealmRoles("master", clientId))
                .extracting(RoleRepresentation::name)
                .contains("create-realm")
                .doesNotContain("admin");

        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(
                restClient,
                () -> tokenClient.clientCredentialsToken(clientId, secret).accessToken());

        // Can create a realm and administer it
        serviceAccountAdmin.createRealm("tenant-alpha");
        ClientRepresentation tenantClient =
                serviceAccountAdmin.ensureServiceAccountClient("tenant-alpha", "tenant-mgmt", "tenant-mgmt-secret");
        assertThat(tenantClient.clientId()).isEqualTo("tenant-mgmt");
        assertThat(tenantClient.serviceAccountsEnabled()).isTrue();

        // Cannot read or manage master
        assertThatThrownBy(() -> serviceAccountAdmin.findClient("master", clientId))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");

        assertThatThrownBy(() -> serviceAccountAdmin.ensureServiceAccountRealmRole("master", clientId, "admin"))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");

        // Cannot manage a realm created by someone else (e.g. platform realm created by bootstrap)
        bootstrapAdmin.createRealm("other-realm");
        assertThatThrownBy(() -> serviceAccountAdmin.ensureServiceAccountClient(
                        "other-realm", "forbidden-client", "forbidden-secret"))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403")
                .hasMessageNotContaining("forbidden-secret");
    }

    @Test
    @DisplayName("Ensures platform realm, operator role and user; a re-run never resets the operator's password")
    void ensuresPlatformRealmOperatorRoleAndUserIdempotently() {
        RestClient restClient = restClient();
        String bootstrapToken = new MasterTokenClient(restClient)
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(restClient, bootstrapToken);

        // First run: creates platform realm, operator role, and operator user with temporary password
        RealmRepresentation firstRealm = bootstrapAdmin.ensureRealm("platform");
        assertThat(firstRealm.realm()).isEqualTo("platform");
        assertThat(firstRealm.enabled()).isTrue();

        RoleRepresentation firstRole = bootstrapAdmin.ensureRealmRole("platform", "operator");
        assertThat(firstRole.id()).isNotBlank();
        assertThat(firstRole.name()).isEqualTo("operator");

        UserRepresentation firstUser =
                bootstrapAdmin.ensureUserWithTemporaryPassword("platform", "operator", "TempOperatorPass1!");
        assertThat(firstUser.id()).isNotBlank();
        assertThat(firstUser.username()).isEqualTo("operator");
        assertThat(firstUser.enabled()).isTrue();
        assertThat(firstUser.requiredActions()).contains("UPDATE_PASSWORD");

        bootstrapAdmin.ensureUserRealmRole("platform", firstUser.id(), "operator");
        assertThat(bootstrapAdmin.userRealmRoles("platform", firstUser.id()))
                .extracting(RoleRepresentation::name)
                .contains("operator");

        CredentialSummary[] firstCredentials = userCredentials(restClient, bootstrapToken, "platform", firstUser.id());
        assertThat(firstCredentials).hasSize(1);
        assertThat(firstCredentials[0].type()).isEqualTo("password");

        // Second run: idempotent — realm, role, user, role mapping, and password credential stay unchanged
        RealmRepresentation secondRealm = bootstrapAdmin.ensureRealm("platform");
        assertThat(secondRealm).isEqualTo(firstRealm);

        RoleRepresentation secondRole = bootstrapAdmin.ensureRealmRole("platform", "operator");
        assertThat(secondRole).isEqualTo(firstRole);

        UserRepresentation secondUser =
                bootstrapAdmin.ensureUserWithTemporaryPassword("platform", "operator", "DifferentTempPass2!");
        assertThat(secondUser).isEqualTo(firstUser);

        bootstrapAdmin.ensureUserRealmRole("platform", secondUser.id(), "operator");
        assertThat(bootstrapAdmin.userRealmRoles("platform", secondUser.id()))
                .extracting(RoleRepresentation::name)
                .contains("operator");

        CredentialSummary[] secondCredentials =
                userCredentials(restClient, bootstrapToken, "platform", secondUser.id());
        assertThat(secondCredentials).containsExactly(firstCredentials[0]);
    }

    @Test
    @DisplayName("Finds an existing user case-insensitively (Keycloak stores usernames in lowercase)")
    void matchesExistingUserCaseInsensitively() {
        RestClient restClient = restClient();
        KeycloakAdminApi bootstrapAdmin = adminClient(restClient);

        bootstrapAdmin.ensureRealm("platform");
        UserRepresentation first =
                bootstrapAdmin.ensureUserWithTemporaryPassword("platform", "MixedCaseOp", "TempPass1!");
        UserRepresentation second =
                bootstrapAdmin.ensureUserWithTemporaryPassword("platform", "MixedCaseOp", "TempPass2!");

        assertThat(first.username()).isEqualTo("mixedcaseop");
        assertThat(second).isEqualTo(first);
    }

    @Test
    @DisplayName("A cached token can administer a realm it just created; no token refresh is needed")
    void cachedTokenCanAdministerNewlyCreatedRealmWithoutRefresh() {
        RestClient restClient = restClient();
        KeycloakAdminApi bootstrapAdmin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-cached-token-test";
        String secret = "cached-token-test-secret";

        bootstrapAdmin.ensureServiceAccountClient("master", clientId, secret);
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");
        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");

        // Obtain ONE token and reuse it (simulating Spring Security's OAuth2 token cache)
        String cachedToken =
                tokenClient.clientCredentialsToken(clientId, secret).accessToken();
        KeycloakAdminApi cachedTokenAdmin = new KeycloakAdminApi(restClient, cachedToken);

        // Creating the realm and immediately managing a client in it both succeed with the SAME token
        cachedTokenAdmin.createRealm("tenant-cached-token");
        ClientRepresentation tenantClient =
                cachedTokenAdmin.ensureServiceAccountClient("tenant-cached-token", "tenant-mgmt", "tenant-mgmt-secret");

        assertThat(tenantClient.clientId()).isEqualTo("tenant-mgmt");
        assertThat(tenantClient.serviceAccountsEnabled()).isTrue();

        // The same token still cannot touch master
        assertThatThrownBy(() -> cachedTokenAdmin.findClient("master", clientId))
                .isInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 403");
    }

    @Test
    @DisplayName("Service account lists only realms it created, including disabled ones, with attributes")
    void serviceAccountListsOnlyRealmsItCreatedIncludingDisabledAndAttributes() {
        RestClient restClient = restClient();
        KeycloakAdminApi bootstrapAdmin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-list-test";
        String secret = "list-realms-test-secret";

        bootstrapAdmin.ensureServiceAccountClient("master", clientId, secret);
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");
        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");
        bootstrapAdmin.ensureRealm("bootstrap-only-realm");

        String token = tokenClient.clientCredentialsToken(clientId, secret).accessToken();
        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(restClient, token);

        serviceAccountAdmin.createRealm(
                "tenant-list-active",
                true,
                Map.of(
                        "identity-provider.tenant", "true",
                        "identity-provider.created-at", "2026-12-03T07:00:00Z"));
        serviceAccountAdmin.createRealm("tenant-list-suspended", false, Map.of("identity-provider.tenant", "true"));

        List<RealmRepresentation> visible = serviceAccountAdmin.listRealms();

        assertThat(visible)
                .extracting(RealmRepresentation::realm)
                .containsExactlyInAnyOrder("tenant-list-active", "tenant-list-suspended")
                .doesNotContain("master", "bootstrap-only-realm");

        RealmRepresentation active = visible.stream()
                .filter(r -> "tenant-list-active".equals(r.realm()))
                .findFirst()
                .orElseThrow();
        assertThat(active.enabled()).isTrue();
        assertThat(active.attributes())
                .containsEntry("identity-provider.tenant", "true")
                .containsEntry("identity-provider.created-at", "2026-12-03T07:00:00Z");

        RealmRepresentation suspended = visible.stream()
                .filter(r -> "tenant-list-suspended".equals(r.realm()))
                .findFirst()
                .orElseThrow();
        assertThat(suspended.enabled()).isFalse();
        assertThat(suspended.attributes()).containsEntry("identity-provider.tenant", "true");
    }

    @Test
    @DisplayName("Ensures operator-cli device client and audience mapper; the password grant is refused")
    void ensuresOperatorCliDeviceClientWithAudienceMapperAndRefusesPasswordGrant() {
        String baseUrl = KeycloakContainers.baseUrl(keycloak);
        RestClient restClient = RestClient.create(baseUrl);
        KeycloakAdminApi bootstrapAdmin = adminClient(restClient);

        bootstrapAdmin.ensureRealm("platform");
        bootstrapAdmin.ensureUserWithTemporaryPassword("platform", "device-test-user", "TempPass1!");

        // First run: creates public device client and audience mapper
        ClientRepresentation firstClient = bootstrapAdmin.ensureDeviceClient("platform", "operator-cli");
        assertThat(firstClient.id()).isNotBlank();
        assertThat(firstClient.clientId()).isEqualTo("operator-cli");
        assertThat(firstClient.protocol()).isEqualTo("openid-connect");
        assertThat(firstClient.enabled()).isTrue();
        assertThat(firstClient.publicClient()).isTrue();
        assertThat(firstClient.serviceAccountsEnabled()).isFalse();
        assertThat(firstClient.standardFlowEnabled()).isFalse();
        assertThat(firstClient.directAccessGrantsEnabled()).isFalse();
        assertThat(firstClient.implicitFlowEnabled()).isFalse();
        assertThat(firstClient.attributes()).containsEntry("oauth2.device.authorization.grant.enabled", "true");

        ProtocolMapperRepresentation firstMapper = bootstrapAdmin.ensureAudienceMapper(
                "platform", "operator-cli", "operator-api-audience", "identity-provider-operator-api");
        assertThat(firstMapper.id()).isNotBlank();
        assertThat(firstMapper.protocolMapper()).isEqualTo("oidc-audience-mapper");
        assertThat(firstMapper.config())
                .containsEntry("included.custom.audience", "identity-provider-operator-api")
                .containsEntry("access.token.claim", "true")
                .containsEntry("id.token.claim", "false");

        // Second run: idempotent — client stays in place and mapper exists exactly once
        ClientRepresentation secondClient = bootstrapAdmin.ensureDeviceClient("platform", "operator-cli");
        ProtocolMapperRepresentation secondMapper = bootstrapAdmin.ensureAudienceMapper(
                "platform", "operator-cli", "operator-api-audience", "identity-provider-operator-api");

        assertThat(secondClient.id()).isEqualTo(firstClient.id());
        assertThat(secondMapper).isEqualTo(firstMapper);
        assertThat(bootstrapAdmin.listProtocolMappers("platform", "operator-cli"))
                .filteredOn(mapper -> "operator-api-audience".equals(mapper.name()))
                .hasSize(1);

        // Converges in place if the mapper's audience was changed (drifted)
        ProtocolMapperRepresentation drifted = bootstrapAdmin.ensureAudienceMapper(
                "platform", "operator-cli", "operator-api-audience", "wrong-audience");
        assertThat(drifted.id()).isEqualTo(firstMapper.id());
        assertThat(drifted.config()).containsEntry("included.custom.audience", "wrong-audience");

        ProtocolMapperRepresentation converged = bootstrapAdmin.ensureAudienceMapper(
                "platform", "operator-cli", "operator-api-audience", "identity-provider-operator-api");
        assertThat(converged.id()).isEqualTo(firstMapper.id());
        assertThat(converged.config()).containsEntry("included.custom.audience", "identity-provider-operator-api");
        assertThat(bootstrapAdmin.listProtocolMappers("platform", "operator-cli"))
                .filteredOn(mapper -> "operator-api-audience".equals(mapper.name()))
                .hasSize(1);

        // Device authorization endpoint works without a browser click
        MultiValueMap<String, String> deviceForm = new LinkedMultiValueMap<>();
        deviceForm.add("client_id", "operator-cli");
        Map<?, ?> deviceResponse = restClient
                .post()
                .uri("/realms/platform/protocol/openid-connect/auth/device")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(deviceForm)
                .retrieve()
                .body(Map.class);
        assertThat(deviceResponse).isNotNull();
        assertThat((String) deviceResponse.get("device_code")).isNotBlank();
        assertThat((String) deviceResponse.get("user_code")).isNotBlank();
        assertThat((String) deviceResponse.get("verification_uri")).startsWith(baseUrl + "/realms/platform/device");

        // Password grant is refused on operator-cli (ADR-0001; assert OAuth error code, not HTTP status)
        MultiValueMap<String, String> passwordForm = new LinkedMultiValueMap<>();
        passwordForm.add("grant_type", "password");
        passwordForm.add("client_id", "operator-cli");
        passwordForm.add("username", "device-test-user");
        passwordForm.add("password", "TempPass1!");
        assertThatThrownBy(() -> restClient
                        .post()
                        .uri("/realms/platform/protocol/openid-connect/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(passwordForm)
                        .retrieve()
                        .toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.class)
                .hasMessageContaining("unauthorized_client");
    }

    @Test
    @DisplayName("PUT /admin/realms/{realm} with partial attributes replaces unspecified custom attributes")
    void realmPutAttributesReplacesCustomAttributes() {
        RestClient restClient = restClient();
        String token = new MasterTokenClient(restClient)
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        KeycloakAdminApi admin = new KeycloakAdminApi(restClient, token);

        String realm = "tenant-attr-put-test";
        admin.createRealm(
                realm,
                false,
                Map.of(
                        "identity-provider.state", "PROVISIONING",
                        "identity-provider.display-name", "Acme"));

        restClient
                .put()
                .uri("/admin/realms/{realm}", realm)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("attributes", Map.of("identity-provider.state", "READY")))
                .retrieve()
                .toBodilessEntity();

        RealmRepresentation updated = admin.findRealm(realm).orElseThrow();

        assertThat(updated.attributes())
                .containsEntry("identity-provider.state", "READY")
                .doesNotContainKey("identity-provider.display-name");
    }

    private CredentialSummary[] userCredentials(RestClient restClient, String token, String realm, String userId) {
        return restClient
                .get()
                .uri("/admin/realms/{realm}/users/{userId}/credentials", realm, userId)
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(CredentialSummary[].class);
    }

    private static Map<String, String> withoutKey(Map<String, String> map, String key) {
        Map<String, String> copy = new HashMap<>(map);
        copy.remove(key);
        return copy;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CredentialSummary(String id, String type) {}
}
