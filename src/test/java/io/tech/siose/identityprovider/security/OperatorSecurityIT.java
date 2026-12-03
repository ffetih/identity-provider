package io.tech.siose.identityprovider.security;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.keycloak.KeycloakContainers;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup.OperatorTestTokens;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("Operator API with real Keycloak tokens (ADR-0003)")
class OperatorSecurityIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static OperatorTestTokens tokens;

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void operatorSecurityProperties(DynamicPropertyRegistry registry) {
        registry.add(
                "identity-provider.operator.issuer", () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform");
        registry.add(
                "identity-provider.operator.jwk-set-uri",
                () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform/protocol/openid-connect/certs");
        registry.add("identity-provider.operator.audience", () -> "identity-provider-operator-api");
    }

    @BeforeAll
    static void seedKeycloak() {
        tokens = KeycloakTestSetup.setupOperatorSecurityTokens(KeycloakContainers.baseUrl(keycloak));
    }

    @Test
    @DisplayName("Valid platform operator token is accepted (200)")
    void validPlatformTokenReturns200() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.validOperatorToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subject").isNotEmpty())
                .andExpect(jsonPath("$.roles[?(@ == 'operator')]").isNotEmpty());
    }

    @Test
    void masterRealmTokenReturns401() throws Exception {
        // Rejected at signature verification: master's signing key is not in platform's JWKS
        mockMvc.perform(get("/v1/operator/whoami").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.masterToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("no matching key")));
    }

    @Test
    @DisplayName("Tenant token is rejected at signature verification, even with operator role and audience (401)")
    void tenantRealmTokenReturns401() throws Exception {
        // Rejected at signature verification: tenant-alpha's signing key is not in platform's JWKS
        mockMvc.perform(get("/v1/operator/whoami").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.tenantToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("no matching key")));
    }

    @Test
    @DisplayName("Platform token with audience but without operator role is forbidden (403)")
    void platformTokenWithoutAudienceReturns401() throws Exception {
        // Signature and issuer pass, rejected by the audience claim validator
        mockMvc.perform(get("/v1/operator/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.platformTokenWithoutAudience()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("The aud claim is not valid")));
    }

    @Test
    void platformTokenWithAudienceButWithoutOperatorRoleReturns403() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.platformTokenWithoutRole()))
                .andExpect(status().isForbidden());
    }
}
