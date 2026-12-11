package io.tech.siose.identityprovider.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/** Unit tests of the audit record written after an {@link Audited} call (ADR-0016). */
@DisplayName("Audit interceptor writes one record per audited call (ADR-0016)")
class AuditInterceptorTest {

    private final AuditInterceptor interceptor = new AuditInterceptor(new AuditLog());

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Successful onboarding records the operator, the new tenant from Location, and success")
    void recordsSuccessfulOnboardingWithOperatorAndTenantFromLocation() throws Exception {
        authenticate(Map.of("preferred_username", "alice", "azp", "operator-cli"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/operator/tenants");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(201);
        response.setHeader("Location", "/v1/operator/tenants/acme");

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("onboard"), null);

            assertThat(audit.single())
                    .containsEntry("audit", true)
                    .containsEntry("auditAction", "tenant.onboard")
                    .containsEntry("auditOutcome", "success")
                    .containsEntry("httpStatus", 201)
                    .containsEntry("actorType", "operator")
                    .containsEntry("actor", "alice")
                    .containsEntry("tenantId", "acme")
                    .containsEntry("resource", "/v1/operator/tenants/acme");
        }
    }

    @Test
    @DisplayName("A refused tenant API call records the tenant client (azp), the path tenant, and denied")
    void recordsDeniedTenantCallWithClientAndPathTenant() throws Exception {
        authenticate(Map.of("azp", "tenant-management", "preferred_username", "service-account-tenant-management"));
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/v1/tenants/acme/clients/web");
        request.setAttribute(
                HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("tenantId", "acme", "clientId", "web"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(403);

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("deleteClient"), null);

            assertThat(audit.single())
                    .containsEntry("auditAction", "client.delete")
                    .containsEntry("auditOutcome", "denied")
                    .containsEntry("httpStatus", 403)
                    .containsEntry("actorType", "tenant-client")
                    .containsEntry("actor", "tenant-management")
                    .containsEntry("tenantId", "acme")
                    .containsEntry("resource", "/v1/tenants/acme/clients/web");
        }
    }

    @Test
    @DisplayName("An exception nobody mapped is recorded as a 500 failure")
    void unmappedExceptionIsRecordedAsFailure() throws Exception {
        authenticate(Map.of("preferred_username", "alice"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/operator/tenants/acme/suspend");
        MockHttpServletResponse response = new MockHttpServletResponse();

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("onboard"), new IllegalStateException("boom"));

            assertThat(audit.single()).containsEntry("auditOutcome", "failure").containsEntry("httpStatus", 500);
        }
    }

    @Test
    @DisplayName("Methods without @Audited (reads) write nothing")
    void unannotatedMethodWritesNothing() throws Exception {
        authenticate(Map.of("preferred_username", "alice"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/operator/tenants");
        MockHttpServletResponse response = new MockHttpServletResponse();

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("list"), null);

            assertThat(audit.events()).isEmpty();
        }
    }

    @Test
    @DisplayName("Control characters in path values can't forge an extra log line")
    void controlCharactersAreNeutralised() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/tenants/x/users");
        request.setAttribute(
                HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("tenantId", "acme\nAUDIT forged success"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(400);

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("onboard"), null);

            assertThat(audit.single())
                    .containsEntry("tenantId", "acme_AUDIT forged success")
                    .containsEntry("actorType", "anonymous");
            assertThat(audit.messages().getFirst()).doesNotContain("\n");
        }
    }

    @Test
    @DisplayName("A percent-encoded path is recorded decoded, so one resource is always written the same way")
    void percentEncodedResourceIsRecordedDecoded() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("PUT", "/v1/tenants/acme/users/u1/roles/orders%3Aread");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(204);

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("assignRole"), null);

            assertThat(audit.single()).containsEntry("resource", "/v1/tenants/acme/users/u1/roles/orders:read");
        }
    }

    @Test
    @DisplayName("An encoded line break in the path is decoded, then neutralised")
    void encodedLineBreakInResourceIsNeutralised() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("PUT", "/v1/tenants/acme/users/u1/roles/x%0AAUDIT%20forged");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(400);

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("assignRole"), null);

            assertThat(audit.single()).containsEntry("resource", "/v1/tenants/acme/users/u1/roles/x_AUDIT forged");
            assertThat(audit.messages().getFirst()).doesNotContain("\n");
        }
    }

    @Test
    @DisplayName("A path that isn't valid percent-encoding is recorded as sent")
    void invalidPercentEncodingIsKeptAsSent() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/tenants/acme/roles/bad%zz");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(400);

        try (AuditCapture audit = AuditCapture.start()) {
            interceptor.afterCompletion(request, response, handler("assignRole"), null);

            assertThat(audit.single()).containsEntry("resource", "/v1/tenants/acme/roles/bad%zz");
        }
    }

    private static void authenticate(Map<String, Object> claims) {
        Jwt.Builder token = Jwt.withTokenValue("token").header("alg", "none").subject("subject-1");
        claims.forEach(token::claim);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token.build(), List.of()));
    }

    private static HandlerMethod handler(String methodName) throws NoSuchMethodException {
        return new HandlerMethod(new SampleController(), SampleController.class.getDeclaredMethod(methodName));
    }

    static class SampleController {

        @Audited("tenant.onboard")
        void onboard() {}

        @Audited("client.delete")
        void deleteClient() {}

        @Audited("user.role.assign")
        void assignRole() {}

        void list() {}
    }
}
