package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.OnboardingResult;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantAlreadyExistsException;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantLifecycleService;
import io.tech.siose.identityprovider.tenant.TenantNotReadyException;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import io.tech.siose.identityprovider.tenant.TenantSummary;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Integration tests of {@link KeycloakTenantStore} and {@link TenantOnboardingService} against a
 * real Keycloak instance using the least-privilege {@code create-realm} service account
 * (ADR-0004, ADR-0005).
 */
@Testcontainers
@DisplayName("KeycloakTenantStore and resumable onboarding against real Keycloak (ADR-0004, ADR-0005)")
class KeycloakTenantStoreIT {

    private static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    private static final String SERVICE_ACCOUNT_SECRET = "tenant-store-it-service-account-secret";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T18:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static String keycloakUrl;
    private static RestClient restClient;
    private static KeycloakAdminApi serviceAccountAdmin;
    private static KeycloakTenantStore tenantStore;

    @BeforeAll
    static void bootstrapKeycloak() {
        // The container has no separate public hostname, so its URL is also the issuer base URL.
        keycloakUrl = KeycloakContainers.baseUrl(keycloak);
        restClient = RestClient.create(keycloakUrl);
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
        tenantStore = new KeycloakTenantStore(serviceAccountAdmin);
    }

    @Test
    @DisplayName("Onboards a tenant with policies, preserved attributes, issuer and audience token claims")
    void onboardsTenantWithPoliciesAudienceAndWorkingManagementToken() {
        TenantOnboardingService service = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);

        OnboardingResult result = service.onboard(new TenantId("acme"), "Acme Corp");

        assertThat(result.tenant().id().value()).isEqualTo("acme");
        assertThat(result.tenant().displayName()).isEqualTo("Acme Corp");
        assertThat(result.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(result.tenant().createdAt()).isEqualTo(FIXED_NOW);
        assertThat(result.issuer()).isEqualTo(keycloakUrl + "/realms/acme");
        assertThat(result.credential().clientId()).isEqualTo("tenant-management");
        assertThat(result.credential().clientSecret()).hasSizeGreaterThanOrEqualTo(43);

        RealmRepresentation realm = serviceAccountAdmin.findRealm("acme").orElseThrow();
        assertThat(realm.enabled()).isTrue();
        assertThat(realm.displayName()).isEqualTo("Acme Corp");
        assertThat(realm.bruteForceProtected()).isTrue();
        assertThat(realm.accessTokenLifespan()).isEqualTo(300);
        assertThat(realm.loginTheme()).isEqualTo("identity-provider");
        // Proves markReady's read-modify-write preserved all other custom attributes
        assertThat(realm.attributes())
                .containsEntry("identity-provider.tenant", "true")
                .containsEntry("identity-provider.state", "READY")
                .containsEntry("identity-provider.created-at", FIXED_NOW.toString());

        String accessToken =
                requestTenantManagementToken("acme", result.credential().clientSecret());
        Map<String, Object> claims = decodeJwtPayload(accessToken);
        assertThat(claims.get("iss")).isEqualTo(result.issuer());
        assertThat(audienceClaim(claims)).contains("identity-provider-tenant-api");
    }

    @Test
    @DisplayName(
            "Resumes after a crash: PROVISIONING blocks tokens with 403, retry activates and old secret gets 401 unauthorized_client")
    void resumesAfterMidOnboardingFailureAndRotatesSecret() {
        FailNextMarkReadyStore flakyStore = new FailNextMarkReadyStore(tenantStore);
        TenantOnboardingService service = new TenantOnboardingService(flakyStore, keycloakUrl, FIXED_CLOCK);

        // First attempt: createProvisioning + configure succeed in Keycloak, then markReady crashes
        assertThatThrownBy(() -> service.onboard(new TenantId("beta"), "Beta Inc"))
                .isInstanceOf(KeycloakAdminException.class);

        String oldSecret = flakyStore.lastCredential.clientSecret();

        // createProvisioning -> find round trip + activation gate (ADR-0005)
        Tenant partial = tenantStore.find(new TenantId("beta")).orElseThrow();
        assertThat(partial.status()).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(partial.displayName()).isEqualTo("Beta Inc");
        assertThat(partial.createdAt()).isEqualTo(FIXED_NOW);
        assertThatThrownBy(() -> requestTenantManagementToken("beta", oldSecret))
                .isInstanceOf(HttpClientErrorException.Forbidden.class)
                .hasMessageContaining("access_denied")
                .hasMessageContaining("Realm not enabled");

        // Retry resumes onboarding, keeps original displayName & createdAt, and rotates the secret
        OnboardingResult resumed = service.onboard(new TenantId("beta"), "Different Name On Retry");

        assertThat(resumed.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(resumed.tenant().displayName()).isEqualTo("Beta Inc");
        assertThat(resumed.tenant().createdAt()).isEqualTo(FIXED_NOW);
        assertThat(resumed.credential().clientSecret()).isNotEqualTo(oldSecret);

        // New secret works with expected issuer & audience; old secret is rejected with invalid_client
        String token = requestTenantManagementToken("beta", resumed.credential().clientSecret());
        Map<String, Object> claims = decodeJwtPayload(token);
        assertThat(claims.get("iss")).isEqualTo(resumed.issuer());
        assertThat(audienceClaim(claims)).contains("identity-provider-tenant-api");

        assertThatThrownBy(() -> requestTenantManagementToken("beta", oldSecret))
                .isInstanceOf(HttpClientErrorException.Unauthorized.class)
                .hasMessageContaining("unauthorized_client");
    }

    @Test
    @DisplayName("Rejects onboarding for an already READY tenant with 409 without rotating its credential")
    void rejectsOnboardingForAlreadyReadyTenantWithoutChangingCredential() {
        TenantOnboardingService service = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);

        OnboardingResult initial = service.onboard(new TenantId("gamma"), "Gamma Ltd");

        assertThatThrownBy(() -> service.onboard(new TenantId("gamma"), "Gamma Ltd"))
                .isInstanceOf(TenantAlreadyExistsException.class)
                .hasMessageContaining("gamma");

        // Original secret still works — nothing was modified
        String token =
                requestTenantManagementToken("gamma", initial.credential().clientSecret());
        assertThat(token).isNotBlank();
    }

    @Test
    @DisplayName("find() returns empty for a realm that lacks the identity-provider.tenant marker")
    void findReturnsEmptyForRealmWithoutTenantMarker() {
        serviceAccountAdmin.createRealm("unmarked-realm");

        assertThat(tenantStore.find(new TenantId("unmarked-realm"))).isEmpty();
    }

    @Test
    @DisplayName("findAll() lists managed tenants and excludes realms without the tenant marker")
    void findAllListsManagedTenantsAndExcludesUnmarkedRealms() {
        TenantOnboardingService service = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);
        service.onboard(new TenantId("delta"), "Delta Co");
        serviceAccountAdmin.createRealm("unmarked-list-realm");

        List<Tenant> tenants = tenantStore.findAll();

        assertThat(tenants)
                .extracting(tenant -> tenant.id().value())
                .contains("delta")
                .doesNotContain("unmarked-list-realm", "master");
    }

    @Test
    @DisplayName("Suspended tenant refuses management tokens and end-user sign-in; activate restores both (I9)")
    void suspendRefusesManagementAndEndUserAuthAndActivateRestoresBoth() {
        TenantOnboardingService onboardingService = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);
        TenantLifecycleService lifecycleService = new TenantLifecycleService(tenantStore, keycloakUrl);

        OnboardingResult onboarded = onboardingService.onboard(new TenantId("epsilon"), "Epsilon Corp");
        String managementSecret = onboarded.credential().clientSecret();
        serviceAccountAdmin.ensureDeviceClient("epsilon", "end-user-app");

        // While ACTIVE: both management token and end-user device sign-in work
        assertThat(requestTenantManagementToken("epsilon", managementSecret)).isNotBlank();
        assertThat(requestDeviceCode("epsilon", "end-user-app")).containsKey("device_code");

        // Suspend: realm disabled, custom attributes preserved, both flows refused (I9)
        TenantSummary suspended = lifecycleService.suspend(new TenantId("epsilon"));
        assertThat(suspended.tenant().status()).isEqualTo(TenantStatus.SUSPENDED);

        RealmRepresentation disabledRealm =
                serviceAccountAdmin.findRealm("epsilon").orElseThrow();
        assertThat(disabledRealm.enabled()).isFalse();
        assertThat(disabledRealm.attributes())
                .containsEntry("identity-provider.tenant", "true")
                .containsEntry("identity-provider.state", "READY")
                .containsEntry("identity-provider.created-at", FIXED_NOW.toString());

        assertThatThrownBy(() -> requestTenantManagementToken("epsilon", managementSecret))
                .isInstanceOf(HttpClientErrorException.Forbidden.class)
                .hasMessageContaining("access_denied")
                .hasMessageContaining("Realm not enabled");
        assertThatThrownBy(() -> requestDeviceCode("epsilon", "end-user-app"))
                .isInstanceOf(HttpClientErrorException.BadRequest.class)
                .hasMessageContaining("Realm not enabled");

        // Activate: both management token and end-user device sign-in work again
        TenantSummary reactivated = lifecycleService.activate(new TenantId("epsilon"));
        assertThat(reactivated.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(requestTenantManagementToken("epsilon", managementSecret)).isNotBlank();
        assertThat(requestDeviceCode("epsilon", "end-user-app")).containsKey("device_code");
    }

    @Test
    @DisplayName("Suspend and activate return 409 for a PROVISIONING realm and leave it disabled (ADR-0005)")
    void suspendAndActivateRejectProvisioningRealm() {
        TenantLifecycleService lifecycleService = new TenantLifecycleService(tenantStore, keycloakUrl);
        TenantId id = new TenantId("zeta-prov");
        tenantStore.createProvisioning(id, "Zeta Prov", FIXED_NOW);

        assertThatThrownBy(() -> lifecycleService.suspend(id)).isInstanceOf(TenantNotReadyException.class);
        assertThatThrownBy(() -> lifecycleService.activate(id)).isInstanceOf(TenantNotReadyException.class);

        RealmRepresentation realm = serviceAccountAdmin.findRealm("zeta-prov").orElseThrow();
        assertThat(realm.enabled()).isFalse();
        assertThat(realm.attributes()).containsEntry("identity-provider.state", "PROVISIONING");
    }

    @Test
    @DisplayName(
            "Rotates management credentials: new secret gets token with audience, old secret gets 401 unauthorized_client")
    void rotateCredentialsIssuesWorkingSecretAndInvalidatesOldSecret() {
        TenantOnboardingService onboardingService = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);
        TenantLifecycleService lifecycleService = new TenantLifecycleService(tenantStore, keycloakUrl);

        OnboardingResult onboarded = onboardingService.onboard(new TenantId("theta"), "Theta Inc");
        String oldSecret = onboarded.credential().clientSecret();

        ManagementCredential rotated = lifecycleService.rotateCredentials(new TenantId("theta"));
        assertThat(rotated.clientId()).isEqualTo("tenant-management");
        assertThat(rotated.clientSecret()).hasSizeGreaterThanOrEqualTo(43).isNotEqualTo(oldSecret);

        // New secret works and preserves the audience mapper
        String token = requestTenantManagementToken("theta", rotated.clientSecret());
        Map<String, Object> claims = decodeJwtPayload(token);
        assertThat(audienceClaim(claims)).contains("identity-provider-tenant-api");

        // Old secret is rejected with 401 unauthorized_client
        assertThatThrownBy(() -> requestTenantManagementToken("theta", oldSecret))
                .isInstanceOf(HttpClientErrorException.Unauthorized.class)
                .hasMessageContaining("unauthorized_client");
    }

    @Test
    @DisplayName("findAll() skips a malformed tenant realm with a warning instead of failing healthy tenants")
    void findAllSkipsMalformedTenantRealm() {
        TenantOnboardingService service = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);
        service.onboard(new TenantId("iota"), "Iota Corp");

        // Manually created realm with tenant marker but invalid slug and missing created-at
        serviceAccountAdmin.createRealm("Bad_Realm", true, Map.of("identity-provider.tenant", "true"));

        List<Tenant> tenants = tenantStore.findAll();

        assertThat(tenants)
                .extracting(tenant -> tenant.id().value())
                .contains("iota")
                .doesNotContain("Bad_Realm");
    }

    @Test
    @DisplayName(
            "Characterization: management token carries typ=Bearer & azp=tenant-management; check disabled realm JWKS")
    void managementTokenClaimsAndDisabledRealmJwksBehaviour() {
        TenantOnboardingService onboardingService = new TenantOnboardingService(tenantStore, keycloakUrl, FIXED_CLOCK);
        TenantLifecycleService lifecycleService = new TenantLifecycleService(tenantStore, keycloakUrl);

        OnboardingResult onboarded = onboardingService.onboard(new TenantId("lambda-char"), "Lambda Char");
        String token = requestTenantManagementToken(
                "lambda-char", onboarded.credential().clientSecret());
        Map<String, Object> claims = decodeJwtPayload(token);

        assertThat(claims.get("typ")).isEqualTo("Bearer");
        assertThat(claims.get("azp")).isEqualTo("tenant-management");

        // Active realm serves JWKS
        JwksResponse activeJwks = restClient
                .get()
                .uri("/realms/{realm}/protocol/openid-connect/certs", "lambda-char")
                .retrieve()
                .body(JwksResponse.class);
        assertThat(activeJwks).isNotNull();
        assertThat(activeJwks.keys()).isNotEmpty();

        // Suspend realm and observe JWKS endpoint behaviour
        lifecycleService.suspend(new TenantId("lambda-char"));
        JwksResponse disabledJwks = restClient
                .get()
                .uri("/realms/{realm}/protocol/openid-connect/certs", "lambda-char")
                .retrieve()
                .body(JwksResponse.class);
        assertThat(disabledJwks).isNotNull();
        assertThat(disabledJwks.keys()).isNotEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requestDeviceCode(String realm, String clientId) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        return restClient
                .post()
                .uri("/realms/{realm}/protocol/openid-connect/auth/device", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Map.class);
    }

    private static String requestTenantManagementToken(String realm, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", KeycloakTenantStore.MANAGEMENT_CLIENT_ID);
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decodeJwtPayload(String jwt) {
        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);
        byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
        return JSON_MAPPER.readValue(new String(decoded, StandardCharsets.UTF_8), Map.class);
    }

    private static List<String> audienceClaim(Map<String, Object> claims) {
        Object aud = claims.get("aud");
        if (aud instanceof String single) {
            return List.of(single);
        }
        if (aud instanceof List<?> list) {
            return list.stream().map(Object::toString).toList();
        }
        return List.of();
    }

    private record JwksResponse(List<Object> keys) {}

    private static final class FailNextMarkReadyStore implements TenantStore {

        private final TenantStore delegate;
        private boolean failMarkReady = true;
        private ManagementCredential lastCredential;

        FailNextMarkReadyStore(TenantStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<Tenant> find(TenantId id) {
            return delegate.find(id);
        }

        @Override
        public List<Tenant> findAll() {
            return delegate.findAll();
        }

        @Override
        public void setEnabled(TenantId id, boolean enabled) {
            delegate.setEnabled(id, enabled);
        }

        @Override
        public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
            delegate.createProvisioning(id, displayName, createdAt);
        }

        @Override
        public ManagementCredential configure(TenantId id) {
            lastCredential = delegate.configure(id);
            return lastCredential;
        }

        @Override
        public void markReady(TenantId id) {
            if (failMarkReady) {
                failMarkReady = false;
                throw new KeycloakAdminException("Simulated failure before markReady");
            }
            delegate.markReady(id);
        }

        @Override
        public ManagementCredential rotateManagementSecret(TenantId id) {
            return delegate.rotateManagementSecret(id);
        }
    }
}
