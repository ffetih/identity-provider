package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.OnboardingResult;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

public final class KeycloakTestSetup {

    private KeycloakTestSetup() {}

    public static OperatorTestTokens setupOperatorSecurityTokens(String baseUrl) {
        RestClient restClient = RestClient.create(baseUrl);
        MasterTokenClient masterTokenClient = new MasterTokenClient(restClient);

        // Set up test-only confidential clients in platform BEFORE bootstrap deletes the bootstrap admin
        String bootstrapToken = masterTokenClient
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(restClient, bootstrapToken);

        bootstrapAdmin.ensureRealm(KeycloakBootstrap.PLATFORM_REALM);
        bootstrapAdmin.ensureRealmRole(KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_ROLE);

        String validClient = "it-operator-valid";
        String validSecret = "it-operator-valid-secret";
        bootstrapAdmin.ensureServiceAccountClient(KeycloakBootstrap.PLATFORM_REALM, validClient, validSecret);
        bootstrapAdmin.ensureServiceAccountRealmRole(
                KeycloakBootstrap.PLATFORM_REALM, validClient, KeycloakBootstrap.OPERATOR_ROLE);
        bootstrapAdmin.ensureAudienceMapper(
                KeycloakBootstrap.PLATFORM_REALM,
                validClient,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE_MAPPER,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE);

        String noAudClient = "it-operator-no-aud";
        String noAudSecret = "it-operator-no-aud-secret";
        bootstrapAdmin.ensureServiceAccountClient(KeycloakBootstrap.PLATFORM_REALM, noAudClient, noAudSecret);
        bootstrapAdmin.ensureServiceAccountRealmRole(
                KeycloakBootstrap.PLATFORM_REALM, noAudClient, KeycloakBootstrap.OPERATOR_ROLE);

        String noRoleClient = "it-operator-no-role";
        String noRoleSecret = "it-operator-no-role-secret";
        bootstrapAdmin.ensureServiceAccountClient(KeycloakBootstrap.PLATFORM_REALM, noRoleClient, noRoleSecret);
        bootstrapAdmin.ensureAudienceMapper(
                KeycloakBootstrap.PLATFORM_REALM,
                noRoleClient,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE_MAPPER,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE);

        // Run the real bootstrap so master/platform match production end state
        String serviceAccountSecret = "it-service-account-secret";
        new KeycloakBootstrap(restClient)
                .run(new BootstrapCredentials(
                        KeycloakContainers.BOOTSTRAP_USERNAME,
                        KeycloakContainers.BOOTSTRAP_PASSWORD,
                        serviceAccountSecret,
                        "platform-operator",
                        "TempOperatorPass1!"));

        String masterToken = masterTokenClient
                .clientCredentialsToken(KeycloakBootstrap.SERVICE_ACCOUNT_CLIENT_ID, serviceAccountSecret)
                .accessToken();

        // Create a tenant realm with a client mimicking BOTH the operator role AND the operator audience
        // to prove issuer + JWKS isolation alone rejects tenant tokens.
        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(restClient, masterToken);
        String tenantRealm = "tenant-alpha";
        String tenantClient = "it-tenant-spoof";
        String tenantSecret = "it-tenant-spoof-secret";
        serviceAccountAdmin.ensureRealm(tenantRealm);
        serviceAccountAdmin.ensureRealmRole(tenantRealm, KeycloakBootstrap.OPERATOR_ROLE);
        serviceAccountAdmin.ensureServiceAccountClient(tenantRealm, tenantClient, tenantSecret);
        serviceAccountAdmin.ensureServiceAccountRealmRole(tenantRealm, tenantClient, KeycloakBootstrap.OPERATOR_ROLE);
        serviceAccountAdmin.ensureAudienceMapper(
                tenantRealm,
                tenantClient,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE_MAPPER,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE);

        return new OperatorTestTokens(
                clientCredentialsToken(restClient, KeycloakBootstrap.PLATFORM_REALM, validClient, validSecret),
                masterToken,
                clientCredentialsToken(restClient, tenantRealm, tenantClient, tenantSecret),
                clientCredentialsToken(restClient, KeycloakBootstrap.PLATFORM_REALM, noAudClient, noAudSecret),
                clientCredentialsToken(restClient, KeycloakBootstrap.PLATFORM_REALM, noRoleClient, noRoleSecret));
    }

    private static String clientCredentialsToken(
            RestClient restClient, String realm, String clientId, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);

        Map<?, ?> response = restClient
                .post()
                .uri("/realms/{realm}/protocol/openid-connect/token", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Map.class);
        if (response == null || !(response.get("access_token") instanceof String token) || token.isBlank()) {
            throw new IllegalStateException(
                    "Empty access_token for client '" + clientId + "' in realm '" + realm + "'");
        }
        return token;
    }

    public record OperatorTestTokens(
            String validOperatorToken,
            String masterToken,
            String tenantToken,
            String platformTokenWithoutAudience,
            String platformTokenWithoutRole) {}

    public static TenantTestTokens setupTenantSecurityTokens(String baseUrl, String serviceAccountSecret) {
        RestClient restClient = RestClient.create(baseUrl);
        MasterTokenClient masterTokenClient = new MasterTokenClient(restClient);

        String bootstrapToken = masterTokenClient
                .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                .accessToken();
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(restClient, bootstrapToken);

        // Set up an operator client in platform before bootstrap deletes the bootstrap admin
        bootstrapAdmin.ensureRealm(KeycloakBootstrap.PLATFORM_REALM);
        bootstrapAdmin.ensureRealmRole(KeycloakBootstrap.PLATFORM_REALM, KeycloakBootstrap.OPERATOR_ROLE);
        bootstrapAdmin.ensureServiceAccountClient(
                KeycloakBootstrap.PLATFORM_REALM, "it-operator-valid", "it-operator-valid-secret");
        bootstrapAdmin.ensureServiceAccountRealmRole(
                KeycloakBootstrap.PLATFORM_REALM, "it-operator-valid", KeycloakBootstrap.OPERATOR_ROLE);
        bootstrapAdmin.ensureAudienceMapper(
                KeycloakBootstrap.PLATFORM_REALM,
                "it-operator-valid",
                KeycloakBootstrap.OPERATOR_API_AUDIENCE_MAPPER,
                KeycloakBootstrap.OPERATOR_API_AUDIENCE);

        // Run real bootstrap with the same service-account secret the facade uses
        new KeycloakBootstrap(restClient)
                .run(new BootstrapCredentials(
                        KeycloakContainers.BOOTSTRAP_USERNAME,
                        KeycloakContainers.BOOTSTRAP_PASSWORD,
                        serviceAccountSecret,
                        "platform-operator",
                        "TempOperatorPass1!"));

        String masterToken = masterTokenClient
                .clientCredentialsToken(KeycloakBootstrap.SERVICE_ACCOUNT_CLIENT_ID, serviceAccountSecret)
                .accessToken();
        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(restClient, masterToken);
        KeycloakTenantStore store = new KeycloakTenantStore(serviceAccountAdmin);

        // Onboard tenant-a and tenant-b using the real KeycloakTenantStore
        TenantOnboardingService onboarding = new TenantOnboardingService(store, baseUrl);
        OnboardingResult tenantA = onboarding.onboard(new TenantId("tenant-a"), "Tenant A");
        OnboardingResult tenantB = onboarding.onboard(new TenantId("tenant-b"), "Tenant B");

        // Create a PROVISIONING tenant (disabled, activation gate closed)
        store.createProvisioning(new TenantId("tenant-prov"), "Tenant Prov", Instant.now());

        // Same-tenant client WITHOUT tenant-api audience (simulates a non-management / end-user app token)
        serviceAccountAdmin.ensureServiceAccountClient("tenant-a", "tenant-a-other-app", "other-app-secret");
        String tenantATokenWithoutAudience =
                clientCredentialsToken(restClient, "tenant-a", "tenant-a-other-app", "other-app-secret");

        // Same-tenant client WITH tenant-api audience but wrong azp (proves azp=tenant-management defense in depth)
        serviceAccountAdmin.ensureServiceAccountClient("tenant-a", "tenant-a-spoof-azp", "spoof-azp-secret");
        serviceAccountAdmin.ensureAudienceMapper(
                "tenant-a",
                "tenant-a-spoof-azp",
                KeycloakTenantStore.AUDIENCE_MAPPER_NAME,
                KeycloakTenantStore.TENANT_API_AUDIENCE);
        String tenantATokenWrongAzp =
                clientCredentialsToken(restClient, "tenant-a", "tenant-a-spoof-azp", "spoof-azp-secret");

        return new TenantTestTokens(
                clientCredentialsToken(
                        restClient,
                        "tenant-a",
                        KeycloakTenantStore.MANAGEMENT_CLIENT_ID,
                        tenantA.credential().clientSecret()),
                clientCredentialsToken(
                        restClient,
                        "tenant-b",
                        KeycloakTenantStore.MANAGEMENT_CLIENT_ID,
                        tenantB.credential().clientSecret()),
                tenantATokenWithoutAudience,
                tenantATokenWrongAzp,
                clientCredentialsToken(
                        restClient, KeycloakBootstrap.PLATFORM_REALM, "it-operator-valid", "it-operator-valid-secret"),
                masterToken);
    }

    public record TenantTestTokens(
            String tenantAManagementToken,
            String tenantBManagementToken,
            String tenantATokenWithoutAudience,
            String tenantATokenWrongAzp,
            String operatorToken,
            String masterToken) {}
}
