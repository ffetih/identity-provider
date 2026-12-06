package io.tech.siose.identityprovider.security;

import io.tech.siose.identityprovider.tenant.Tenant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Resolves {@link AuthenticatedTenant} controller parameters from {@link TenantAuthentication} and
 * verifies that the authenticated tenant ID matches Spring MVC's {@code {tenantId}} path variable
 * (ADR-0006, I5).
 */
class AuthenticatedTenantArgumentResolver implements HandlerMethodArgumentResolver {

    private static final Logger log = LoggerFactory.getLogger(AuthenticatedTenantArgumentResolver.class);

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(AuthenticatedTenant.class)
                && Tenant.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof TenantAuthentication tenantAuthentication)) {
            throw new AccessDeniedException("Authenticated tenant is required");
        }

        String pathTenantId = extractPathTenantId(webRequest);
        Tenant authenticatedTenant = tenantAuthentication.tenant();
        if (pathTenantId == null
                || !pathTenantId.equals(authenticatedTenant.id().value())) {
            log.warn(
                    "Tenant mismatch between authentication ('{}') and request path ('{}')",
                    authenticatedTenant.id().value(),
                    pathTenantId);
            throw new AccessDeniedException("Authenticated tenant does not match request path");
        }

        return authenticatedTenant;
    }

    @SuppressWarnings("unchecked")
    private static String extractPathTenantId(NativeWebRequest webRequest) {
        Object attribute = webRequest.getAttribute(
                HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (attribute instanceof Map<?, ?> variables) {
            Object value = ((Map<String, Object>) variables).get("tenantId");
            return value instanceof String s ? s : null;
        }
        return null;
    }
}
