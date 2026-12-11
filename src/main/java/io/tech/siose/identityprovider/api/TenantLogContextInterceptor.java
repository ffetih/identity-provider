package io.tech.siose.identityprovider.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Puts the request's tenant in the MDC as {@value #MDC_KEY}, so every log line written while a
 * controller handles {@code /v1/tenants/{tenantId}/…} or {@code /v1/operator/tenants/{tenantId}/…}
 * carries it, not only the audit line (ADR-0016). A search by tenant then finds the controller's
 * and the engine adapters' lines too (drill D2, finding 10).
 *
 * <p>An interceptor, not a filter: the tenant is Spring MVC's {@code {tenantId}} path variable,
 * known only once the handler is mapped. On the Tenant API, Spring Security has bound the token to
 * that tenant by then (ADR-0006); on the Operator API it is the tenant acted on. A value that isn't
 * a plain tenant slug is left out, so a crafted path can't put anything else into the logs.
 */
public class TenantLogContextInterceptor implements HandlerInterceptor {

    public static final String MDC_KEY = "tenantId";

    private static final Pattern SAFE_TENANT_ID = Pattern.compile("^[a-z0-9-]{1,63}$");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> map
                && map.get(MDC_KEY) instanceof String tenantId
                && SAFE_TENANT_ID.matcher(tenantId).matches()) {
            MDC.put(MDC_KEY, tenantId);
        }
        return true;
    }

    /** Runs after the exception handler, so its error lines carry the tenant too. */
    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        MDC.remove(MDC_KEY);
    }
}
