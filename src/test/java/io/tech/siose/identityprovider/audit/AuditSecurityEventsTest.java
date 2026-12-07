package io.tech.siose.identityprovider.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Security denials and correlation ids through the real filter chains (ADR-0016): a rejected token
 * and a missing role are audited, a request without any token is not, and every response carries
 * an {@code X-Correlation-Id} that matches the audit line.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Security denials are audited and responses carry a correlation id (ADR-0016)")
class AuditSecurityEventsTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("A presented but invalid token is audited as auth.rejected (401) with the response's correlation id")
    void invalidTokenIsAuditedAsAuthRejected() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            MvcResult result = mockMvc.perform(get("/v1/operator/tenants").header("Authorization", "Bearer not-a-jwt"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().exists("X-Correlation-Id"))
                    .andReturn();

            assertThat(audit.single())
                    .containsEntry("auditAction", "auth.rejected")
                    .containsEntry("auditOutcome", "denied")
                    .containsEntry("httpStatus", 401)
                    .containsEntry("actorType", "anonymous")
                    .containsEntry("resource", "/v1/operator/tenants")
                    .containsEntry("correlationId", result.getResponse().getHeader("X-Correlation-Id"));
            assertThat(audit.messages().getFirst()).doesNotContain("not-a-jwt");
        }
    }

    @Test
    @DisplayName("A token without the operator role is audited as access.denied (403) with the operator as actor")
    void missingRoleIsAuditedAsAccessDenied() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            mockMvc.perform(get("/v1/operator/tenants")
                            .with(jwt().jwt(token -> token.subject("user-1").claim("preferred_username", "bob"))
                                    .authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                    .andExpect(status().isForbidden());

            assertThat(audit.single())
                    .containsEntry("auditAction", "access.denied")
                    .containsEntry("httpStatus", 403)
                    .containsEntry("actorType", "operator")
                    .containsEntry("actor", "bob");
        }
    }

    @Test
    @DisplayName("A request without any token gets 401 but no audit line (scanner noise)")
    void requestWithoutTokenIsNotAudited() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            mockMvc.perform(get("/v1/operator/tenants")).andExpect(status().isUnauthorized());

            assertThat(audit.events()).isEmpty();
        }
    }

    @Test
    @DisplayName("A safe caller-supplied X-Correlation-Id is kept; an unsafe one is replaced")
    void callerCorrelationIdIsKeptOnlyWhenSafe() throws Exception {
        mockMvc.perform(get("/actuator/health").header("X-Correlation-Id", "portal-42.abc_DEF"))
                .andExpect(header().string("X-Correlation-Id", "portal-42.abc_DEF"));

        MvcResult replaced = mockMvc.perform(get("/actuator/health").header("X-Correlation-Id", "bad id\r\nforged"))
                .andReturn();
        assertThat(replaced.getResponse().getHeader("X-Correlation-Id"))
                .isNotEqualTo("bad id\r\nforged")
                .matches("^[0-9a-f-]{36}$");
    }

    @Test
    @DisplayName("Audit fields hold identifiers only, never the token (I10)")
    void auditFieldsNeverContainTheToken() throws Exception {
        try (AuditCapture audit = AuditCapture.start()) {
            mockMvc.perform(get("/v1/operator/tenants").header("Authorization", "Bearer secret-looking-token"))
                    .andExpect(status().isUnauthorized());

            assertThat(audit.events()).hasSize(1);

            for (Map<String, Object> event : audit.events()) {
                assertThat(event.values())
                        .noneMatch(value -> String.valueOf(value).contains("secret-looking-token"));
            }
            assertThat(audit.messages()).noneMatch(message -> message.contains("secret-looking-token"));
        }
    }
}
