package io.tech.siose.identityprovider.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

/** Unit tests of the tenant in the MDC (ADR-0016, drill D2 finding 10). */
@DisplayName("The path's tenant is in the MDC while the request is handled")
class TenantLogContextInterceptorTest {

    private final TenantLogContextInterceptor interceptor = new TenantLogContextInterceptor();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("The path's tenantId is in the MDC from preHandle until afterCompletion")
    void pathTenantIsInTheMdcUntilCompletion() {
        MockHttpServletRequest request = request(Map.of("tenantId", "acme", "userId", "u1"));

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
        assertThat(MDC.get("tenantId")).isEqualTo("acme");

        interceptor.afterCompletion(request, response, new Object(), null);
        assertThat(MDC.get("tenantId")).isNull();
    }

    @Test
    @DisplayName("A path without a tenant, or with one that isn't a plain slug, puts nothing in the MDC")
    void missingOrUnsafeTenantIsLeftOut() {
        interceptor.preHandle(new MockHttpServletRequest("GET", "/v1/operator/tenants"), response, new Object());
        assertThat(MDC.get("tenantId")).isNull();

        interceptor.preHandle(request(Map.of("tenantId", "acme\nAUDIT forged")), response, new Object());
        assertThat(MDC.get("tenantId")).isNull();
    }

    private static MockHttpServletRequest request(Map<String, String> pathVariables) {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/tenants/acme/users/u1/roles/x");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, pathVariables);
        return request;
    }
}
