package io.tech.siose.identityprovider.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.keycloak.KeycloakContainers;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup.TenantTestTokens;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantLifecycleService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end integration tests of the Tenant API security filter chain against real Keycloak
 * RS256 tokens, proving cross-tenant isolation (I5), plane/client separation, and immediate I9
 * enforcement when a tenant is suspended (ADR-0006).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("Tenant API security and isolation with real Keycloak tokens (ADR-0006, I5, I9)")
class TenantSecurityIT {

    private static final String SERVICE_ACCOUNT_SECRET = "tenant-security-it-service-account-secret";

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static TenantTestTokens tokens;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TenantLifecycleService lifecycleService;

    @DynamicPropertySource
    static void tenantSecurityProperties(DynamicPropertyRegistry registry) {
        registry.add("identity-provider.keycloak.base-url", () -> KeycloakContainers.baseUrl(keycloak));
        registry.add("identity-provider.issuer-base-url", () -> KeycloakContainers.baseUrl(keycloak));
        registry.add(
                "identity-provider.operator.issuer", () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform");
        registry.add(
                "identity-provider.operator.jwk-set-uri",
                () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform/protocol/openid-connect/certs");
        registry.add("IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET", () -> SERVICE_ACCOUNT_SECRET);
    }

    @BeforeAll
    static void seedKeycloak() {
        tokens = KeycloakTestSetup.setupTenantSecurityTokens(
                KeycloakContainers.baseUrl(keycloak), SERVICE_ACCOUNT_SECRET);
    }

    @Test
    @DisplayName("Valid tenant-a management token accesses /v1/tenants/tenant-a/configuration (200)")
    void validTenantTokenReturns200() throws Exception {
        String expectedIssuer = KeycloakContainers.baseUrl(keycloak) + "/realms/tenant-a";

        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantAManagementToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("tenant-a"))
                .andExpect(jsonPath("$.issuer").value(expectedIssuer))
                .andExpect(jsonPath("$.discoveryUrl").value(expectedIssuer + "/.well-known/openid-configuration"));
    }

    @Test
    @DisplayName("Cross-tenant token (tenant-b) is rejected on tenant-a with 401 (I5)")
    void crossTenantTokenReturns401() throws Exception {
        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantBManagementToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.UNAUTHORIZED.toString()));
    }

    @Test
    @DisplayName("Unknown, PROVISIONING, and reserved platform tenant paths all return 401")
    void unknownProvisioningAndReservedTenantPathsReturn401() throws Exception {
        mockMvc.perform(get("/v1/tenants/unknown-co/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantAManagementToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/tenants/tenant-prov/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantAManagementToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/tenants/platform/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.operatorToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/tenants/master/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.masterToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName("Operator, master, wrong-audience, and wrong-azp tokens are all rejected on tenant-a with 401")
    void nonManagementTokensReturn401() throws Exception {
        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.operatorToken()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.masterToken()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantATokenWithoutAudience()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantATokenWrongAzp()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName(
            "Suspended tenant refuses still-valid management token immediately with 403 tenant-suspended; activate restores 200 (I9)")
    void suspendedTenantRefusesStillValidTokenImmediatelyAndActivateRestoresAccess() throws Exception {
        // Still-valid token works before suspend
        mockMvc.perform(get("/v1/tenants/tenant-b/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantBManagementToken()))
                .andExpect(status().isOk());

        // Suspend tenant-b: the EXACT SAME still-valid token is refused immediately with 403 tenant-suspended
        lifecycleService.suspend(new TenantId("tenant-b"));
        try {
            mockMvc.perform(get("/v1/tenants/tenant-b/configuration")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantBManagementToken()))
                    .andExpect(status().isForbidden())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_SUSPENDED.toString()));
        } finally {
            lifecycleService.activate(new TenantId("tenant-b"));
        }

        // Reactivated: same still-valid token works again
        mockMvc.perform(get("/v1/tenants/tenant-b/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantBManagementToken()))
                .andExpect(status().isOk());
    }
}
