package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Verifies that {@link AuthenticatedTenantArgumentResolver} injects the authenticated
 * {@link Tenant} only when it matches Spring MVC's {@code {tenantId}} path variable and fails
 * loudly on any mismatch (ADR-0006, I5).
 */
@DisplayName("AuthenticatedTenantArgumentResolver path-to-authentication binding (ADR-0006, I5)")
class AuthenticatedTenantArgumentResolverTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-06T00:00:00Z");

    private final AuthenticatedTenantArgumentResolver resolver = new AuthenticatedTenantArgumentResolver();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Returns the authenticated tenant when it matches the {tenantId} path variable")
    void resolvesMatchingAuthenticatedTenant() throws Exception {
        Tenant acme = new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT);
        SecurityContextHolder.getContext().setAuthentication(tenantAuth(acme));

        MockHttpServletRequest request = requestWithPathTenant("acme");
        Object resolved = resolver.resolveArgument(tenantParameter(), null, new ServletWebRequest(request), null);

        assertThat(resolved).isSameAs(acme);
    }

    @Test
    @DisplayName("Throws AccessDeniedException when authenticated tenant does not match the {tenantId} path variable")
    void rejectsMismatchedPathTenant() throws Exception {
        Tenant tenantA = new Tenant(new TenantId("tenant-a"), "Tenant A", TenantStatus.ACTIVE, CREATED_AT);
        SecurityContextHolder.getContext().setAuthentication(tenantAuth(tenantA));

        MockHttpServletRequest request = requestWithPathTenant("tenant-b");
        assertThatThrownBy(
                        () -> resolver.resolveArgument(tenantParameter(), null, new ServletWebRequest(request), null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Throws AccessDeniedException when no TenantAuthentication is present")
    void rejectsMissingTenantAuthentication() throws Exception {
        MockHttpServletRequest request = requestWithPathTenant("acme");
        assertThatThrownBy(
                        () -> resolver.resolveArgument(tenantParameter(), null, new ServletWebRequest(request), null))
                .isInstanceOf(AccessDeniedException.class);
    }

    private static TenantAuthentication tenantAuth(Tenant tenant) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("service-account-tenant-management")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        return new TenantAuthentication(
                jwt,
                tenant,
                List.of(new SimpleGrantedAuthority(TenantAuthenticationManagerResolver.ROLE_TENANT_MANAGEMENT)));
    }

    private static MockHttpServletRequest requestWithPathTenant(String tenantId) {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/v1/tenants/" + tenantId + "/configuration");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("tenantId", tenantId));
        return request;
    }

    private static MethodParameter tenantParameter() throws NoSuchMethodException {
        Method method = DummyHandler.class.getDeclaredMethod("handle", Tenant.class);
        return new MethodParameter(method, 0);
    }

    private static final class DummyHandler {
        @SuppressWarnings("unused")
        void handle(@AuthenticatedTenant Tenant tenant) {}
    }
}
