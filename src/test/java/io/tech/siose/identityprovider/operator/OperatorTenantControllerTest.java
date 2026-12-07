package io.tech.siose.identityprovider.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.audit.AuditCapture;
import io.tech.siose.identityprovider.tenant.IdentityBackendException;
import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * MockMvc tests of {@code POST /v1/operator/tenants} with the full application context and an
 * in-memory {@link TenantStore}, covering 201 response shape, validation and error mapping, security,
 * I10 (secret returned once and never logged), and I11 (no engine terms outside the OIDC issuer URL).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Operator API POST /v1/operator/tenants (ADR-0003, ADR-0005, I10, I11)")
class OperatorTenantControllerTest {

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryTenantStore fakeStore;

    @BeforeEach
    void resetStore() {
        fakeStore.reset();
    }

    @Test
    @DisplayName("Onboards a tenant and returns 201 with Location header, issuer, and management credential")
    void onboardsTenantAndReturns201WithLocationAndBody() throws Exception {
        mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/operator/tenants/acme"))
                .andExpect(jsonPath("$.tenantId").value("acme"))
                .andExpect(jsonPath("$.displayName").value("Acme Corp"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.issuer").value("http://localhost:8180/realms/acme"))
                .andExpect(jsonPath("$.managementClient.clientId").value("tenant-management"))
                .andExpect(jsonPath("$.managementClient.clientSecret").value("generated-secret-1"))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "Acme", "-acme", "acme_1", "master", "platform", "admin", "system"})
    @DisplayName("Rejects invalid tenant slugs and reserved platform names with 400 ProblemDetail")
    void rejectsInvalidSlugAndReservedNameWith400(String badTenantId) throws Exception {
        mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"" + badTenantId + "\",\"displayName\":\"Acme Corp\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("tenantId"));
    }

    @Test
    @DisplayName("Rejects blank tenantId and displayName with 400 ProblemDetail field errors")
    void rejectsBlankRequestFieldsWith400() throws Exception {
        mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"","displayName":"  "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("displayName"))
                .andExpect(jsonPath("$.errors[1].field").value("tenantId"));
    }

    @Test
    @DisplayName("Returns management secret once on 201; later 409 and application logs never contain it (I10)")
    void returns409WhenTenantAlreadyExistsAndNeverRepeatsOrLogsSecret(CapturedOutput output) throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        String secret = extractSecret(created.getResponse().getContentAsString());
        assertThat(secret).isNotBlank();

        MvcResult conflict = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_ALREADY_EXISTS.toString()))
                .andReturn();

        assertThat(conflict.getResponse().getContentAsString()).doesNotContain(secret);
        assertThat(output.getAll()).doesNotContain(secret);
    }

    @Test
    @DisplayName("201 response never contains 'realm' or 'keycloak' outside the OIDC issuer URL (I11)")
    @SuppressWarnings("unchecked")
    void successResponseContainsNoKeycloakOrRealmOutsideIssuer() throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        Map<String, Object> body =
                new LinkedHashMap<>(JSON_MAPPER.readValue(created.getResponse().getContentAsString(), Map.class));
        assertThat((String) body.remove("issuer")).endsWith("/realms/acme");

        String bodyWithoutIssuer = JSON_MAPPER.writeValueAsString(body);
        assertThat(bodyWithoutIssuer).doesNotContainIgnoringCase("realm").doesNotContainIgnoringCase("keycloak");
    }

    @Test
    @DisplayName("Backend failure during onboarding returns 502 with correlationId and hides engine details (I11)")
    void returns502WithCorrelationIdAndHidesBackendDetails() throws Exception {
        fakeStore.failNextConfigure = true;

        MvcResult result = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDENTITY_BACKEND_ERROR.toString()))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContainIgnoringCase("keycloak")
                .doesNotContainIgnoringCase("realm");
    }

    @Test
    @DisplayName("Requires authentication (401) and the operator role (403)")
    void requiresAuthenticationAndOperatorRole() throws Exception {
        String body = """
                {"tenantId":"acme","displayName":"Acme Corp"}
                """;

        mockMvc.perform(post("/v1/operator/tenants")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/v1/operator/tenants")
                        .with(jwt().jwt(token -> token.subject("viewer-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_viewer")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName("GET /v1/operator/tenants/{id} returns tenant metadata without the management secret (I10, I11)")
    @SuppressWarnings("unchecked")
    void getsTenantByIdWithoutManagementSecret() throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String secret = extractSecret(created.getResponse().getContentAsString());

        MvcResult fetched = mockMvc.perform(get("/v1/operator/tenants/acme").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("acme"))
                .andExpect(jsonPath("$.displayName").value("Acme Corp"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.issuer").value("http://localhost:8180/realms/acme"))
                .andExpect(jsonPath("$.managementClient").doesNotExist())
                .andReturn();

        String raw = fetched.getResponse().getContentAsString();
        assertThat(raw).doesNotContain(secret);

        Map<String, Object> body = new LinkedHashMap<>(JSON_MAPPER.readValue(raw, Map.class));
        assertThat((String) body.remove("issuer")).endsWith("/realms/acme");
        assertThat(JSON_MAPPER.writeValueAsString(body))
                .doesNotContainIgnoringCase("realm")
                .doesNotContainIgnoringCase("keycloak");
    }

    @Test
    @DisplayName("GET /v1/operator/tenants/{id} returns 404 ProblemDetail when tenant does not exist")
    void getMissingTenantReturns404() throws Exception {
        mockMvc.perform(get("/v1/operator/tenants/missing-co").with(operatorJwt()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_FOUND.toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "Bad_Id", "master", "platform"})
    @DisplayName("GET /v1/operator/tenants/{id} rejects invalid or reserved tenant IDs with 400 ProblemDetail")
    void getInvalidTenantIdReturns400(String badId) throws Exception {
        mockMvc.perform(get("/v1/operator/tenants/" + badId).with(operatorJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("tenantId"));
    }

    @Test
    @DisplayName(
            "GET /v1/operator/tenants returns empty list initially, then tenants sorted by tenantId without secrets")
    void listsTenantsSortedByIdWithoutSecrets() throws Exception {
        mockMvc.perform(get("/v1/operator/tenants").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenants").isArray())
                .andExpect(jsonPath("$.tenants").isEmpty());

        MvcResult zeta = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"zeta","displayName":"Zeta LLC"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        MvcResult alpha = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"alpha","displayName":"Alpha Inc"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        MvcResult listResult = mockMvc.perform(get("/v1/operator/tenants").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenants.length()").value(2))
                .andExpect(jsonPath("$.tenants[0].tenantId").value("alpha"))
                .andExpect(jsonPath("$.tenants[0].issuer").value("http://localhost:8180/realms/alpha"))
                .andExpect(jsonPath("$.tenants[1].tenantId").value("zeta"))
                .andExpect(jsonPath("$.tenants[1].issuer").value("http://localhost:8180/realms/zeta"))
                .andReturn();

        String body = listResult.getResponse().getContentAsString();
        assertThat(body)
                .doesNotContain(extractSecret(zeta.getResponse().getContentAsString()))
                .doesNotContain(extractSecret(alpha.getResponse().getContentAsString()));
    }

    @Test
    @DisplayName("GET list and inspect endpoints require authentication (401) and operator role (403)")
    void getAndListRequireAuthenticationAndOperatorRole() throws Exception {
        mockMvc.perform(get("/v1/operator/tenants"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/operator/tenants/acme"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/operator/tenants")
                        .with(jwt().jwt(token -> token.subject("viewer-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/operator/tenants/acme")
                        .with(jwt().jwt(token -> token.subject("viewer-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName("POST suspend and activate toggle tenant status and return 200 without secret")
    void suspendsAndActivatesTenant() throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String secret = extractSecret(created.getResponse().getContentAsString());

        MvcResult suspended = mockMvc.perform(
                        post("/v1/operator/tenants/acme/suspend").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("acme"))
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.managementClient").doesNotExist())
                .andReturn();
        assertThat(suspended.getResponse().getContentAsString()).doesNotContain(secret);

        mockMvc.perform(post("/v1/operator/tenants/acme/activate").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("acme"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.managementClient").doesNotExist());
    }

    @Test
    @DisplayName("POST suspend and activate return 409 ProblemDetail for a PROVISIONING tenant (ADR-0005)")
    void suspendAndActivateReturn409ForProvisioningTenant() throws Exception {
        fakeStore.putProvisioning(new TenantId("half-done"), "Half Done");

        mockMvc.perform(post("/v1/operator/tenants/half-done/suspend").with(operatorJwt()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_READY.toString()));

        mockMvc.perform(post("/v1/operator/tenants/half-done/activate").with(operatorJwt()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_READY.toString()));
    }

    @Test
    @DisplayName("POST suspend and activate return 404 for missing tenant and 400 for invalid ID")
    void suspendAndActivateReturn404And400() throws Exception {
        mockMvc.perform(post("/v1/operator/tenants/missing-co/suspend").with(operatorJwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_FOUND.toString()));

        mockMvc.perform(post("/v1/operator/tenants/master/activate").with(operatorJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()));
    }

    @Test
    @DisplayName("POST suspend and activate require authentication (401) and operator role (403)")
    void suspendAndActivateRequireAuthenticationAndOperatorRole() throws Exception {
        mockMvc.perform(post("/v1/operator/tenants/acme/suspend"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/v1/operator/tenants/acme/activate")
                        .with(jwt().jwt(token -> token.subject("viewer-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName(
            "POST credentials/rotate returns a new secret, logs operator subject, and hides secrets and engine terms (I10, I11)")
    void rotatesCredentialsLogsOperatorSubjectAndHidesSecret(CapturedOutput output) throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"acme","displayName":"Acme Corp"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String firstSecret = extractSecret(created.getResponse().getContentAsString());

        MvcResult rotated = mockMvc.perform(
                        post("/v1/operator/tenants/acme/credentials/rotate").with(operatorJwt()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.clientId").value("tenant-management"))
                .andExpect(jsonPath("$.clientSecret").isNotEmpty())
                .andReturn();

        String raw = rotated.getResponse().getContentAsString();
        assertThat(raw)
                .doesNotContain(firstSecret)
                .doesNotContainIgnoringCase("realm")
                .doesNotContainIgnoringCase("keycloak");

        Map<?, ?> body = JSON_MAPPER.readValue(raw, Map.class);
        String newSecret = (String) body.get("clientSecret");
        assertThat(newSecret).isNotEqualTo(firstSecret);

        assertThat(output.getAll())
                .contains("operator-1")
                .doesNotContain(firstSecret)
                .doesNotContain(newSecret);
    }

    @Test
    @DisplayName("POST credentials/rotate returns 409 for PROVISIONING, 404 for missing, and 400 for invalid ID")
    void rotateReturns409And404And400() throws Exception {
        fakeStore.putProvisioning(new TenantId("half-done"), "Half Done");

        mockMvc.perform(post("/v1/operator/tenants/half-done/credentials/rotate")
                        .with(operatorJwt()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_READY.toString()));

        mockMvc.perform(post("/v1/operator/tenants/missing-co/credentials/rotate")
                        .with(operatorJwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_FOUND.toString()));

        mockMvc.perform(post("/v1/operator/tenants/master/credentials/rotate").with(operatorJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()));
    }

    @Test
    @DisplayName("POST credentials/rotate requires authentication (401) and operator role (403)")
    void rotateRequiresAuthenticationAndOperatorRole() throws Exception {
        mockMvc.perform(post("/v1/operator/tenants/acme/credentials/rotate"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/v1/operator/tenants/acme/credentials/rotate")
                        .with(jwt().jwt(token -> token.subject("viewer-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName(
            "Onboarding and rotation each write one audit line with operator and tenant, never the secret (ADR-0016, I10)")
    void onboardingAndRotationAreAuditedWithoutTheSecret() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            MvcResult created = mockMvc.perform(post("/v1/operator/tenants")
                            .with(operatorJwt())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"tenantId":"acme","displayName":"Acme Corp"}
                                    """))
                    .andExpect(status().isCreated())
                    .andReturn();
            MvcResult rotated = mockMvc.perform(
                            post("/v1/operator/tenants/acme/credentials/rotate").with(operatorJwt()))
                    .andExpect(status().isOk())
                    .andReturn();

            String firstSecret = extractSecret(created.getResponse().getContentAsString());
            String rotatedSecret = (String) JSON_MAPPER
                    .readValue(rotated.getResponse().getContentAsString(), Map.class)
                    .get("clientSecret");

            assertThat(audit.events()).hasSize(2);
            assertThat(audit.events().get(0))
                    .containsEntry("auditAction", "tenant.onboard")
                    .containsEntry("auditOutcome", "success")
                    .containsEntry("actorType", "operator")
                    .containsEntry("actor", "operator-1")
                    .containsEntry("tenantId", "acme")
                    .containsEntry("resource", "/v1/operator/tenants/acme");
            assertThat(audit.events().get(1))
                    .containsEntry("auditAction", "tenant.credentials.rotate")
                    .containsEntry("tenantId", "acme");
            for (String secret : List.of(firstSecret, rotatedSecret)) {
                assertThat(audit.messages()).noneMatch(message -> message.contains(secret));
                assertThat(audit.events())
                        .allSatisfy(event -> assertThat(event.values())
                                .noneMatch(value -> String.valueOf(value).contains(secret)));
            }
        }
    }

    @Test
    @DisplayName("A failed onboarding is audited as a failure with its status (ADR-0016)")
    void failedOnboardingIsAuditedAsFailure() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            mockMvc.perform(post("/v1/operator/tenants")
                            .with(operatorJwt())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"tenantId":"master","displayName":"Nope"}
                                    """))
                    .andExpect(status().isBadRequest());

            assertThat(audit.single())
                    .containsEntry("auditAction", "tenant.onboard")
                    .containsEntry("auditOutcome", "failure")
                    .containsEntry("httpStatus", 400)
                    .containsEntry("resource", "/v1/operator/tenants");
        }
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor operatorJwt() {
        return jwt().jwt(token -> token.subject("operator-1")).authorities(new SimpleGrantedAuthority("ROLE_operator"));
    }

    @SuppressWarnings("unchecked")
    private static String extractSecret(String json) {
        Map<String, Object> body = JSON_MAPPER.readValue(json, Map.class);
        Map<String, Object> client = (Map<String, Object>) body.get("managementClient");
        return (String) client.get("clientSecret");
    }

    @TestConfiguration
    static class FakeStoreConfiguration {

        @Bean
        @Primary
        InMemoryTenantStore inMemoryTenantStore() {
            return new InMemoryTenantStore();
        }
    }

    static class InMemoryTenantStore implements TenantStore {

        private final Map<TenantId, Tenant> tenants = new LinkedHashMap<>();
        private int secretCounter;
        private boolean failNextConfigure;

        void reset() {
            tenants.clear();
            secretCounter = 0;
            failNextConfigure = false;
        }

        @Override
        public Optional<Tenant> find(TenantId id) {
            return Optional.ofNullable(tenants.get(id));
        }

        @Override
        public List<Tenant> findAll() {
            return List.copyOf(tenants.values());
        }

        @Override
        public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
            tenants.put(id, new Tenant(id, displayName, TenantStatus.PROVISIONING, createdAt));
        }

        @Override
        public ManagementCredential configure(TenantId id) {
            if (failNextConfigure) {
                failNextConfigure = false;
                throw new SimulatedBackendException("Keycloak admin failed on /admin/realms/" + id.value());
            }
            return new ManagementCredential("tenant-management", "generated-secret-" + (++secretCounter));
        }

        @Override
        public void markReady(TenantId id) {
            tenants.compute(
                    id,
                    (k, current) ->
                            new Tenant(current.id(), current.displayName(), TenantStatus.ACTIVE, current.createdAt()));
        }

        @Override
        public void setEnabled(TenantId id, boolean enabled) {
            tenants.computeIfPresent(
                    id,
                    (k, current) -> new Tenant(
                            current.id(),
                            current.displayName(),
                            enabled ? TenantStatus.ACTIVE : TenantStatus.SUSPENDED,
                            current.createdAt()));
        }

        @Override
        public ManagementCredential rotateManagementSecret(TenantId id) {
            return new ManagementCredential("tenant-management", "generated-secret-" + (++secretCounter));
        }

        void putProvisioning(TenantId id, String displayName) {
            tenants.put(id, new Tenant(id, displayName, TenantStatus.PROVISIONING, Instant.now()));
        }

        private static final class SimulatedBackendException extends IdentityBackendException {
            SimulatedBackendException(String message) {
                super(message);
            }
        }
    }
}
