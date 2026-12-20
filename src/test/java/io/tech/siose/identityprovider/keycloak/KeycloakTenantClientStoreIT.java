package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.client.ClientAlreadyExistsException;
import io.tech.siose.identityprovider.client.ClientId;
import io.tech.siose.identityprovider.client.ClientNotFoundException;
import io.tech.siose.identityprovider.client.ClientSecret;
import io.tech.siose.identityprovider.client.CreatedTenantClient;
import io.tech.siose.identityprovider.client.ProtectedClientException;
import io.tech.siose.identityprovider.client.RedirectUri;
import io.tech.siose.identityprovider.client.TenantClient;
import io.tech.siose.identityprovider.client.TenantClientService;
import io.tech.siose.identityprovider.client.TenantClientType;
import io.tech.siose.identityprovider.tenant.OnboardingResult;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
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
 * Integration tests of {@link KeycloakTenantClientStore} and {@link TenantClientService} against
 * real Keycloak 26.8.2, proving client CRUD, secret preservation on update, secret rotation,
 * management-client protection (I7), built-in client hiding (I11), and password/implicit flow
 * prohibition (I8).
 */
@Testcontainers
@DisplayName("KeycloakTenantClientStore CRUD, I7 protection, and I8 flow restrictions against real Keycloak")
class KeycloakTenantClientStoreIT {

    private static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    private static final String SERVICE_ACCOUNT_SECRET = "client-store-it-service-account-secret";
    private static final TenantId TENANT = new TenantId("acme");
    private static final TenantId OTHER_TENANT = new TenantId("globex");

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static RestClient restClient;
    private static KeycloakAdminApi serviceAccountAdmin;
    private static TenantClientService clientService;
    private static String managementSecret;

    @BeforeAll
    static void seedTenant() {
        String baseUrl = KeycloakContainers.baseUrl(keycloak);
        restClient = RestClient.create(baseUrl);
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(
                restClient,
                new MasterTokenClient(restClient)
                        .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                        .accessToken());

        bootstrapAdmin.ensureServiceAccountClient("master", SERVICE_ACCOUNT_CLIENT_ID, SERVICE_ACCOUNT_SECRET);
        bootstrapAdmin.ensureServiceAccountRealmRole("master", SERVICE_ACCOUNT_CLIENT_ID, "create-realm");
        bootstrapAdmin.ensureDefaultClientScope("master", SERVICE_ACCOUNT_CLIENT_ID, "kc-admin-api");

        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        serviceAccountAdmin = new KeycloakAdminApi(
                restClient,
                () -> tokenClient
                        .clientCredentialsToken(SERVICE_ACCOUNT_CLIENT_ID, SERVICE_ACCOUNT_SECRET)
                        .accessToken());

        KeycloakTenantStore tenantStore = new KeycloakTenantStore(serviceAccountAdmin);
        TenantOnboardingService onboardingService = new TenantOnboardingService(tenantStore, baseUrl);
        OnboardingResult onboarded = onboardingService.onboard(TENANT, "Acme Corp");
        managementSecret = onboarded.credential().clientSecret();
        onboardingService.onboard(OTHER_TENANT, "Globex Inc");

        // Create a human user in the tenant realm so I8 password-grant tests hit real client checks
        serviceAccountAdmin.ensureUserWithTemporaryPassword(TENANT.value(), "alice", "TempPass1!");

        clientService = new TenantClientService(new KeycloakTenantClientStore(serviceAccountAdmin));
    }

    @Test
    @DisplayName("Creates, updates (preserving secret), rotates secret, and deletes a SERVICE_M2M client")
    void m2mClientLifecyclePreservesSecretOnUpdateAndRotatesCleanly() {
        ClientId id = new ClientId("billing-m2m");
        CreatedTenantClient created =
                clientService.create(TENANT, id, "Billing M2M", TenantClientType.SERVICE_M2M, List.of(), List.of());

        assertThat(created.client().type()).isEqualTo(TenantClientType.SERVICE_M2M);
        assertThat(created.client().enabled()).isTrue();
        assertThat(created.clientSecret()).hasSizeGreaterThanOrEqualTo(43);

        // Initial secret gets a real client_credentials token
        String initialSecret = created.clientSecret();
        assertThat(requestClientCredentialsToken(TENANT.value(), id.value(), initialSecret))
                .isNotBlank();

        // Update displayName without rotating secret -> initial secret MUST still work
        TenantClient updated = clientService.update(TENANT, id, "Billing M2M v2", true, List.of(), List.of());
        assertThat(updated.displayName()).isEqualTo("Billing M2M v2");
        assertThat(requestClientCredentialsToken(TENANT.value(), id.value(), initialSecret))
                .isNotBlank();

        // Rotate secret -> new secret works, old secret gets 401 unauthorized_client
        ClientSecret rotated = clientService.rotateSecret(TENANT, id);
        assertThat(rotated.clientSecret()).isNotEqualTo(initialSecret);
        assertThat(requestClientCredentialsToken(TENANT.value(), id.value(), rotated.clientSecret()))
                .isNotBlank();
        assertThatThrownBy(() -> requestClientCredentialsToken(TENANT.value(), id.value(), initialSecret))
                .isInstanceOf(HttpClientErrorException.Unauthorized.class)
                .hasMessageContaining("unauthorized_client");

        // Delete -> gone from Keycloak and service
        clientService.delete(TENANT, id);
        assertThatThrownBy(() -> clientService.get(TENANT, id)).isInstanceOf(ClientNotFoundException.class);
        assertThat(serviceAccountAdmin.findClient(TENANT.value(), id.value())).isEmpty();
    }

    @Test
    @DisplayName(
            "Hides tenant-management and Keycloak built-in clients from list and refuses all access to tenant-management (I7, I11)")
    void hidesBuiltInsAndProtectsTenantManagementClient() {
        clientService.create(
                TENANT,
                new ClientId("portal-web"),
                "Portal Web",
                TenantClientType.WEB_CONFIDENTIAL,
                List.of(new RedirectUri("https://portal.acme.com/callback")),
                List.of());

        List<TenantClient> listed = clientService.list(TENANT);
        assertThat(listed)
                .extracting(c -> c.clientId().value())
                .contains("portal-web")
                .doesNotContain("tenant-management", "realm-management", "admin-cli", "account", "broker");

        // Built-in Keycloak clients are invisible (404)
        assertThatThrownBy(() -> clientService.get(TENANT, new ClientId("realm-management")))
                .isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> clientService.delete(TENANT, new ClientId("admin-cli")))
                .isInstanceOf(ClientNotFoundException.class);

        // tenant-management is strictly protected (403 ProtectedClientException)
        ClientId mgmt = new ClientId("tenant-management");
        assertThatThrownBy(() -> clientService.get(TENANT, mgmt)).isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> clientService.update(TENANT, mgmt, "Hacked", false, List.of(), List.of()))
                .isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> clientService.rotateSecret(TENANT, mgmt)).isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> clientService.delete(TENANT, mgmt)).isInstanceOf(ProtectedClientException.class);

        // Management client still works untouched
        assertThat(requestClientCredentialsToken(TENANT.value(), "tenant-management", managementSecret))
                .isNotBlank();
    }

    @Test
    @DisplayName(
            "All client types enforce I8 (no password grant, no implicit flow); PUBLIC_PKCE enforces S256 and gets Web Origins")
    void allClientTypesEnforceI8AndPublicPkceEnforcesS256() {
        RedirectUri cb = new RedirectUri("https://spa.acme.com/callback");
        CreatedTenantClient web = clientService.create(
                TENANT, new ClientId("i8-web"), "I8 Web", TenantClientType.WEB_CONFIDENTIAL, List.of(cb), List.of());
        CreatedTenantClient spa = clientService.create(
                TENANT, new ClientId("i8-spa"), "I8 SPA", TenantClientType.PUBLIC_PKCE, List.of(cb), List.of());
        CreatedTenantClient m2m = clientService.create(
                TENANT, new ClientId("i8-m2m"), "I8 M2M", TenantClientType.SERVICE_M2M, List.of(), List.of());

        assertThat(spa.clientSecret()).isNull();

        // Inspect real Keycloak representations for I8 flags and PKCE S256
        ClientRepresentation spaRep =
                serviceAccountAdmin.findClient(TENANT.value(), "i8-spa").orElseThrow();
        assertThat(spaRep.publicClient()).isTrue();
        assertThat(spaRep.standardFlowEnabled()).isTrue();
        assertThat(spaRep.directAccessGrantsEnabled()).isFalse();
        assertThat(spaRep.implicitFlowEnabled()).isFalse();
        assertThat(spaRep.attributes()).containsEntry("pkce.code.challenge.method", "S256");
        assertThat(spaRep.webOrigins()).containsExactly("+");

        ClientRepresentation webRep =
                serviceAccountAdmin.findClient(TENANT.value(), "i8-web").orElseThrow();
        assertThat(webRep.publicClient()).isFalse();
        assertThat(webRep.directAccessGrantsEnabled()).isFalse();
        assertThat(webRep.implicitFlowEnabled()).isFalse();
        assertThat(webRep.webOrigins()).isEmpty();

        // Password grant is refused at runtime by Keycloak for all 3 types (I8)
        assertPasswordGrantRefused("i8-web", web.clientSecret());
        assertPasswordGrantRefused("i8-spa", null);
        assertPasswordGrantRefused("i8-m2m", m2m.clientSecret());
    }

    @Test
    @DisplayName(
            "Creating a client colliding with a Keycloak built-in ID maps 409 to ClientAlreadyExistsException instead of 502")
    void builtInClientIdCollisionReturns409Not502() {
        assertThatThrownBy(() -> clientService.create(
                        TENANT,
                        new ClientId("account"),
                        "Account Spoof",
                        TenantClientType.SERVICE_M2M,
                        List.of(),
                        List.of()))
                .isInstanceOf(ClientAlreadyExistsException.class)
                .hasMessageContaining("account");
    }

    @Test
    @DisplayName(
            "Post-logout redirect URIs are stored as Keycloak's '##'-joined attribute, survive rotation, and can be cleared (#95)")
    void postLogoutRedirectUrisRoundTripThroughKeycloak() {
        ClientId id = new ClientId("logout-web");
        RedirectUri home = new RedirectUri("https://portal.acme.com/");
        RedirectUri goodbye = new RedirectUri("https://portal.acme.com/goodbye");
        RedirectUri callback = new RedirectUri("https://portal.acme.com/callback");

        clientService.create(
                TENANT, id, "Logout Web", TenantClientType.WEB_CONFIDENTIAL, List.of(callback), List.of(home, goodbye));

        assertThat(serviceAccountAdmin
                        .findClient(TENANT.value(), id.value())
                        .orElseThrow()
                        .attributes())
                .containsEntry(
                        "post.logout.redirect.uris", "https://portal.acme.com/##https://portal.acme.com/goodbye");
        assertThat(clientService.get(TENANT, id).postLogoutRedirectUris()).containsExactly(home, goodbye);

        // Rotating the secret rebuilds the client payload; the URIs must survive it
        clientService.rotateSecret(TENANT, id);
        assertThat(clientService.get(TENANT, id).postLogoutRedirectUris()).containsExactly(home, goodbye);

        // An update without the list clears it in Keycloak too
        clientService.update(TENANT, id, "Logout Web", true, List.of(callback), List.of());
        assertThat(clientService.get(TENANT, id).postLogoutRedirectUris()).isEmpty();
    }

    private static void assertPasswordGrantRefused(String clientId, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", clientId);
        if (clientSecret != null) {
            form.add("client_secret", clientSecret);
        }
        form.add("username", "alice");
        form.add("password", "TempPass1!");

        assertThatThrownBy(() -> restClient
                        .post()
                        .uri("/realms/{realm}/protocol/openid-connect/token", TENANT.value())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.class)
                .hasMessageContaining("unauthorized_client");
    }

    @Test
    @DisplayName(
            "Another tenant's client is not found there, its secret gets no token there, and the client ID is free there (I5)")
    void clientsAndTheirSecretsAreIsolatedPerTenant() {
        ClientId id = new ClientId("shared-app");
        String acmeSecret = clientService
                .create(TENANT, id, "Acme app", TenantClientType.SERVICE_M2M, List.of(), List.of())
                .clientSecret();

        assertThatThrownBy(() -> clientService.get(OTHER_TENANT, id)).isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> clientService.update(OTHER_TENANT, id, "Hijacked", false, List.of(), List.of()))
                .isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> clientService.rotateSecret(OTHER_TENANT, id))
                .isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> clientService.delete(OTHER_TENANT, id)).isInstanceOf(ClientNotFoundException.class);

        // The same client ID is free in globex, with its own secret
        String globexSecret = clientService
                .create(OTHER_TENANT, id, "Globex app", TenantClientType.SERVICE_M2M, List.of(), List.of())
                .clientSecret();
        assertThat(globexSecret).isNotEqualTo(acmeSecret);

        // Acme's secret gets no token from globex's realm
        assertThatThrownBy(() -> requestClientCredentialsToken(OTHER_TENANT.value(), id.value(), acmeSecret))
                .isInstanceOf(HttpClientErrorException.class);

        clientService.delete(OTHER_TENANT, id);
        assertThat(clientService.get(TENANT, id).displayName()).isEqualTo("Acme app");
        assertThat(requestClientCredentialsToken(TENANT.value(), id.value(), acmeSecret))
                .isNotBlank();
    }

    private static String requestClientCredentialsToken(String realm, String clientId, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);

        TokenResponse response = restClient
                .post()
                .uri("/realms/{realm}/protocol/openid-connect/token", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(TokenResponse.class);
        assertThat(response).isNotNull();
        return response.accessToken();
    }
}
