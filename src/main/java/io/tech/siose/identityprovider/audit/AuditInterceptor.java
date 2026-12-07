package io.tech.siose.identityprovider.audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Writes one audit record after every call to an {@link Audited} controller method, whatever its
 * outcome (ADR-0016). Running after completion means the response status is final, including
 * errors mapped by the exception handler.
 */
public class AuditInterceptor implements HandlerInterceptor {

    private static final Pattern ONBOARDED_TENANT = Pattern.compile("^/v1/operator/tenants/([^/]+)$");

    private final AuditLog auditLog;

    public AuditInterceptor(AuditLog auditLog) {
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog must not be null");
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!(handler instanceof HandlerMethod method)) {
            return;
        }
        Audited audited = method.getMethodAnnotation(Audited.class);
        if (audited == null) {
            return;
        }
        int status = response.getStatus();
        if (ex != null && status < 400) {
            // An exception nobody mapped becomes a 500 after this point.
            status = 500;
        }
        String location = response.getHeader(HttpHeaders.LOCATION);
        String resource = location != null ? location : request.getRequestURI();

        auditLog.record(new AuditEvent(
                audited.value(),
                AuditOutcome.fromStatus(status),
                status,
                AuditActor.current(request),
                tenantId(request, location),
                resource));
    }

    private static String tenantId(HttpServletRequest request, String location) {
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (vars instanceof Map<?, ?> map && map.get("tenantId") instanceof String tenantId) {
            return tenantId;
        }
        if (location != null) {
            // Onboarding has no tenantId in its path; the new tenant's location carries it.
            Matcher matcher = ONBOARDED_TENANT.matcher(location);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        return null;
    }
}
