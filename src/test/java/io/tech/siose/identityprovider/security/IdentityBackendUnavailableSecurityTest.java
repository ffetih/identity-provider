package io.tech.siose.identityprovider.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.tenant.IdentityBackendException;
import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end MockMvc tests of authentication while the identity engine is down (ADR-0009). Keycloak
 * is pointed at a port nothing listens on, so signing keys can't be fetched; a fake tenant store
 * simulates a failing tenant lookup. Both the Tenant and the Operator chain must answer {@code 503}
 * with {@code Retry-After} and no {@code WWW-Authenticate} challenge, because the token was never
 * judged.
 */
@SpringBootTest(
        properties = {
            "identity-provider.keycloak.base-url=http://127.0.0.1:1",
            "identity-provider.operator.jwk-set-uri=http://127.0.0.1:1/realms/platform/protocol/openid-connect/certs",
            // Short timeouts: where the dead port drops packets instead of refusing (a firewall, WSL's
            // mirrored network), the defaults would make every request here wait 2 s.
            "identity-provider.keycloak.connect-timeout=300ms",
            "identity-provider.keycloak.read-timeout=300ms"
        })
@AutoConfigureMockMvc
@DisplayName("Authentication while the identity engine is down answers 503, not 401 (ADR-0009)")
class IdentityBackendUnavailableSecurityTest {

    // The issuer base URL stays at its default, so the cheap issuer pre-filter (ADR-0006) still passes.
    private static final String ISSUER_BASE = "http://localhost:8180";

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("Tenant API: a failing tenant lookup answers 503 with Retry-After")
    void tenantLookupFailureAnswers503() throws Exception {
        expect503(mockMvc.perform(get("/v1/tenants/down/configuration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + unverifiableToken(ISSUER_BASE + "/realms/down"))));
    }

    @Test
    @DisplayName("Tenant API: signing keys that can't be fetched answer 503 with Retry-After")
    void tenantJwksFailureAnswers503() throws Exception {
        expect503(mockMvc.perform(get("/v1/tenants/acme/configuration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + unverifiableToken(ISSUER_BASE + "/realms/acme"))));
    }

    @Test
    @DisplayName("Operator API: signing keys that can't be fetched answer 503 with Retry-After")
    void operatorJwksFailureAnswers503() throws Exception {
        expect503(mockMvc.perform(get("/v1/operator/whoami")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + unverifiableToken(ISSUER_BASE + "/realms/platform"))));
    }

    @Test
    @DisplayName("A missing token is still 401 with a WWW-Authenticate challenge")
    void missingTokenIsStill401() throws Exception {
        mockMvc.perform(get("/v1/tenants/acme/configuration"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE));
    }

    private static void expect503(ResultActions result) throws Exception {
        result.andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, ProblemTypes.RETRY_AFTER_SECONDS))
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDENTITY_BACKEND_UNAVAILABLE.toString()))
                .andExpect(jsonPath("$.status").value(503));
    }

    /**
     * A well-formed RS256 JWT with a fake signature. Verifying it needs the signing keys, so the
     * decoder must try to fetch them, which fails against the dead port.
     */
    private static String unverifiableToken(String issuer) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"test-key\"}";
        String payload = "{\"iss\":\"" + issuer + "\",\"exp\":"
                + Instant.now().plusSeconds(300).getEpochSecond() + "}";
        return encoder.encodeToString(header.getBytes(StandardCharsets.UTF_8))
                + "."
                + encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "."
                + encoder.encodeToString("not-a-real-signature".getBytes(StandardCharsets.UTF_8));
    }

    @TestConfiguration
    static class FakeTenantStoreConfiguration {

        @Bean
        @Primary
        TenantStore unavailableAwareTenantStore() {
            return new TenantStore() {

                @Override
                public Optional<Tenant> find(TenantId id) {
                    if (id.value().equals("down")) {
                        throw new IdentityBackendException("simulated outage") {};
                    }
                    return Optional.of(
                            new Tenant(id, "Test Tenant", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z")));
                }

                @Override
                public List<Tenant> findAll() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public ManagementCredential configure(TenantId id) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void markReady(TenantId id) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void setEnabled(TenantId id, boolean enabled) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public ManagementCredential rotateManagementSecret(TenantId id) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }
}
