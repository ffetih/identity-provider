package io.tech.siose.identityprovider.tenantapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.client.ClientId;
import io.tech.siose.identityprovider.client.ClientSecret;
import io.tech.siose.identityprovider.client.CreatedTenantClient;
import io.tech.siose.identityprovider.client.RedirectUri;
import io.tech.siose.identityprovider.client.TenantClient;
import io.tech.siose.identityprovider.client.TenantClientStore;
import io.tech.siose.identityprovider.client.TenantClientType;
import io.tech.siose.identityprovider.security.TenantAuthentication;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * MockMvc tests with the full context and a fake {@link TenantClientStore} for
 * {@code /v1/tenants/{tenantId}/clients}, covering CRUD, I7 (403 on {@code tenant-management}),
 * I10 (secrets returned once and never logged), I11 (no engine terms), and path-to-auth binding.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Tenant API /v1/tenants/{tenantId}/clients (plan §5.2, I7, I10, I11)")
class TenantClientControllerTest {

    private static final Tenant ACME =
            new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryClientStore fakeStore;

    @BeforeEach
    void resetStore() {
        fakeStore.reset();
    }

    @Test
    @DisplayName(
            "Creates, lists, gets, updates, rotates, and deletes a confidential client without leaking secrets or engine terms (I10, I11)")
    void fullCrudWithNoStoreAndSecretProtection(CapturedOutput output) throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "web-portal",
                                  "displayName": "Web Portal",
                                  "type": "WEB_CONFIDENTIAL",
                                  "redirectUris": ["https://portal.acme.com/callback"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/tenants/acme/clients/web-portal"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.clientId").value("web-portal"))
                .andExpect(jsonPath("$.type").value("WEB_CONFIDENTIAL"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.clientSecret").value("client-secret-1"))
                .andReturn();

        String initialSecret = "client-secret-1";
        assertNoEngineTerms(created.getResponse().getContentAsString());

        // GET and LIST never return the secret (I10)
        MvcResult fetched = mockMvc.perform(
                        get("/v1/tenants/acme/clients/web-portal").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientSecret").doesNotExist())
                .andReturn();
        assertThat(fetched.getResponse().getContentAsString()).doesNotContain(initialSecret);
        assertNoEngineTerms(fetched.getResponse().getContentAsString());

        MvcResult listed = mockMvc.perform(get("/v1/tenants/acme/clients").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clients.length()").value(1))
                .andExpect(jsonPath("$.clients[0].clientId").value("web-portal"))
                .andReturn();
        assertThat(listed.getResponse().getContentAsString()).doesNotContain(initialSecret);

        // PUT updates metadata
        mockMvc.perform(put("/v1/tenants/acme/clients/web-portal")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "displayName": "Web Portal v2",
                                  "enabled": false,
                                  "redirectUris": ["https://v2.acme.com/callback"]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Web Portal v2"))
                .andExpect(jsonPath("$.enabled").value(false));

        // Rotate returns new secret with Cache-Control: no-store
        MvcResult rotated = mockMvc.perform(post("/v1/tenants/acme/clients/web-portal/credentials/rotate")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.clientId").value("web-portal"))
                .andExpect(jsonPath("$.clientSecret").value("client-secret-2"))
                .andReturn();
        assertNoEngineTerms(rotated.getResponse().getContentAsString());

        // DELETE returns 204
        mockMvc.perform(delete("/v1/tenants/acme/clients/web-portal").with(tenantAuth(ACME)))
                .andExpect(status().isNoContent());

        // Neither secret ever appeared in logs (I10)
        assertThat(output.getAll()).doesNotContain(initialSecret).doesNotContain("client-secret-2");
    }

    @Test
    @DisplayName("Creates PUBLIC_PKCE client without clientSecret and rejects secret rotation with 409")
    void publicPkceHasNoSecretAndRefusesRotation() throws Exception {
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "acme-spa",
                                  "displayName": "Acme SPA",
                                  "type": "PUBLIC_PKCE",
                                  "redirectUris": ["http://localhost:3000/callback"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.clientId").value("acme-spa"))
                .andExpect(jsonPath("$.clientSecret").doesNotExist());

        mockMvc.perform(post("/v1/tenants/acme/clients/acme-spa/credentials/rotate")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.PUBLIC_CLIENT_SECRET.toString()));
    }

    @Test
    @DisplayName("Refuses every operation on tenant-management with 403 protected-client (I7)")
    void refusesEveryOperationOnTenantManagementWith403() throws Exception {
        mockMvc.perform(get("/v1/tenants/acme/clients/tenant-management").with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.PROTECTED_CLIENT.toString()));

        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "tenant-management",
                                  "displayName": "Spoof",
                                  "type": "SERVICE_M2M"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.PROTECTED_CLIENT.toString()));

        mockMvc.perform(put("/v1/tenants/acme/clients/tenant-management")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"displayName": "Spoof", "enabled": false}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.PROTECTED_CLIENT.toString()));

        mockMvc.perform(post("/v1/tenants/acme/clients/tenant-management/credentials/rotate")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.PROTECTED_CLIENT.toString()));

        mockMvc.perform(delete("/v1/tenants/acme/clients/tenant-management").with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.PROTECTED_CLIENT.toString()));
    }

    @Test
    @DisplayName("Maps validation errors to 400, missing client to 404, and duplicate client to 409")
    void maps400And404And409ProblemDetails() throws Exception {
        // Invalid redirect URI (non-localhost HTTP) -> 400
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "bad-uri-app",
                                  "displayName": "Bad URI",
                                  "type": "WEB_CONFIDENTIAL",
                                  "redirectUris": ["http://evil.example.com/cb"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("redirectUris"));

        // Invalid clientId -> 400
        mockMvc.perform(get("/v1/tenants/acme/clients/Bad_ID").with(tenantAuth(ACME)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("clientId"));

        // Missing client -> 404
        mockMvc.perform(get("/v1/tenants/acme/clients/does-not-exist").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.CLIENT_NOT_FOUND.toString()));

        // Duplicate client -> 409
        String createBody = """
                {"clientId": "dup-svc", "displayName": "Dup", "type": "SERVICE_M2M"}
                """;
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ProblemTypes.CLIENT_ALREADY_EXISTS.toString()));

        // PUT without enabled -> 400 validation error and client stays enabled (never silently disabled)
        mockMvc.perform(put("/v1/tenants/acme/clients/dup-svc")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"displayName": "Dup Renamed"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("enabled"));
        mockMvc.perform(get("/v1/tenants/acme/clients/dup-svc").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
    }

    @Test
    @DisplayName("Accepts, returns, validates and clears postLogoutRedirectUris (#95)")
    void handlesPostLogoutRedirectUris() throws Exception {
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "portal",
                                  "displayName": "Portal",
                                  "type": "WEB_CONFIDENTIAL",
                                  "redirectUris": ["http://localhost:8081/login/oauth2/code/acme"],
                                  "postLogoutRedirectUris": ["http://localhost:8081/"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.postLogoutRedirectUris[0]").value("http://localhost:8081/"));

        mockMvc.perform(get("/v1/tenants/acme/clients/portal").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.postLogoutRedirectUris[0]").value("http://localhost:8081/"));

        // An invalid URI is reported against postLogoutRedirectUris, not redirectUris
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "bad-logout",
                                  "displayName": "Bad Logout",
                                  "type": "WEB_CONFIDENTIAL",
                                  "redirectUris": ["https://ok.acme.com/cb"],
                                  "postLogoutRedirectUris": ["http://evil.example.com/"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("postLogoutRedirectUris"));

        // Machine clients have no users to sign out
        mockMvc.perform(post("/v1/tenants/acme/clients")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "worker",
                                  "displayName": "Worker",
                                  "type": "SERVICE_M2M",
                                  "postLogoutRedirectUris": ["https://ok.acme.com/"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("postLogoutRedirectUris"));

        // PUT replaces the lists: leaving postLogoutRedirectUris out clears it
        mockMvc.perform(put("/v1/tenants/acme/clients/portal")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "displayName": "Portal",
                                  "enabled": true,
                                  "redirectUris": ["http://localhost:8081/login/oauth2/code/acme"]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.postLogoutRedirectUris.length()").value(0));
    }

    @Test
    @DisplayName("Requires authentication (401) and rejects mismatched tenant path (403)")
    void enforcesAuthenticationAndTenantPathBinding() throws Exception {
        mockMvc.perform(get("/v1/tenants/acme/clients"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Authenticated as acme, trying to access /v1/tenants/other-co/clients -> 403 from argument resolver
        mockMvc.perform(get("/v1/tenants/other-co/clients").with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    private static void assertNoEngineTerms(String json) {
        assertThat(json).doesNotContainIgnoringCase("realm").doesNotContainIgnoringCase("keycloak");
    }

    private static RequestPostProcessor tenantAuth(Tenant tenant) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("service-account-tenant-management")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        TenantAuthentication auth =
                new TenantAuthentication(jwt, tenant, List.of(new SimpleGrantedAuthority("ROLE_tenant_management")));
        return SecurityMockMvcRequestPostProcessors.authentication(auth);
    }

    @TestConfiguration
    static class FakeClientStoreConfiguration {

        @Bean
        @Primary
        InMemoryClientStore inMemoryClientStore() {
            return new InMemoryClientStore();
        }
    }

    static class InMemoryClientStore implements TenantClientStore {

        private final Map<ClientId, TenantClient> clients = new LinkedHashMap<>();
        private int secretCounter;

        void reset() {
            clients.clear();
            secretCounter = 0;
        }

        @Override
        public Optional<TenantClient> find(TenantId tenantId, ClientId clientId) {
            return Optional.ofNullable(clients.get(clientId));
        }

        @Override
        public List<TenantClient> findAll(TenantId tenantId) {
            return List.copyOf(clients.values());
        }

        @Override
        public CreatedTenantClient create(
                TenantId tenantId,
                ClientId clientId,
                String displayName,
                TenantClientType type,
                List<RedirectUri> redirectUris,
                List<RedirectUri> postLogoutRedirectUris) {
            TenantClient client =
                    new TenantClient(clientId, displayName, type, true, redirectUris, postLogoutRedirectUris);
            clients.put(clientId, client);
            String secret = type.isConfidential() ? "client-secret-" + (++secretCounter) : null;
            return new CreatedTenantClient(client, secret);
        }

        @Override
        public TenantClient update(
                TenantId tenantId,
                ClientId clientId,
                String displayName,
                boolean enabled,
                List<RedirectUri> redirectUris,
                List<RedirectUri> postLogoutRedirectUris) {
            TenantClient existing = clients.get(clientId);
            TenantClient updated = new TenantClient(
                    clientId, displayName, existing.type(), enabled, redirectUris, postLogoutRedirectUris);
            clients.put(clientId, updated);
            return updated;
        }

        @Override
        public void delete(TenantId tenantId, ClientId clientId) {
            clients.remove(clientId);
        }

        @Override
        public ClientSecret rotateSecret(TenantId tenantId, ClientId clientId) {
            return new ClientSecret(clientId, "client-secret-" + (++secretCounter));
        }
    }
}
