package io.tech.siose.identityprovider.security;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.audit.AuditActor;
import io.tech.siose.identityprovider.audit.AuditEvent;
import io.tech.siose.identityprovider.audit.AuditLog;
import io.tech.siose.identityprovider.audit.AuditOutcome;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

class ProblemDetailSecurityHandlers {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailSecurityHandlers.class);

    private static final Pattern TENANT_PATH = Pattern.compile("^/v1/tenants/([^/]+)");

    private final JsonMapper jsonMapper;
    private final AuditLog auditLog;
    private final AuthenticationEntryPoint bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
    private final AccessDeniedHandler bearerAccessDeniedHandler = new BearerTokenAccessDeniedHandler();

    ProblemDetailSecurityHandlers(JsonMapper jsonMapper, AuditLog auditLog) {
        this.jsonMapper = jsonMapper;
        this.auditLog = auditLog;
    }

    AuthenticationEntryPoint bearerAuthenticationEntryPoint() {
        return (HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) -> {
            if (authException instanceof IdentityBackendAuthenticationException) {
                // The token was never judged: no WWW-Authenticate challenge, just 503 + Retry-After (ADR-0009).
                log.error(
                        "Identity backend unavailable during authentication: {}",
                        authException.getMessage(),
                        authException.getCause());
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                response.setHeader(HttpHeaders.RETRY_AFTER, ProblemTypes.RETRY_AFTER_SECONDS);
                writeProblem(
                        request,
                        response,
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ProblemTypes.IDENTITY_BACKEND_UNAVAILABLE,
                        "Identity Engine Unavailable",
                        "The identity engine is temporarily unavailable. Retry later.");
                return;
            }
            bearerEntryPoint.commence(request, response, authException);
            HttpStatus status = HttpStatus.resolve(response.getStatus());
            if (status == null) {
                status = HttpStatus.UNAUTHORIZED;
                response.setStatus(status.value());
            }
            // A presented but rejected token (expired, forged, another tenant's: I5) is a security
            // event. A request with no token at all is not: that is mostly scanners (ADR-0016).
            String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                audit("auth.rejected", status.value(), AuditActor.ANONYMOUS, request);
            }
            writeProblem(
                    request,
                    response,
                    status,
                    ProblemTypes.UNAUTHORIZED,
                    "Unauthorized",
                    "Authentication is required.");
        };
    }

    AccessDeniedHandler bearerAccessDeniedHandler() {
        return (HttpServletRequest request,
                HttpServletResponse response,
                AccessDeniedException accessDeniedException) -> {
            bearerAccessDeniedHandler.handle(request, response, accessDeniedException);
            audit("access.denied", HttpStatus.FORBIDDEN.value(), AuditActor.current(request), request);
            writeProblem(
                    request, response, HttpStatus.FORBIDDEN, ProblemTypes.FORBIDDEN, "Forbidden", "Access is denied.");
        };
    }

    AccessDeniedHandler tenantAccessDeniedHandler() {
        return (HttpServletRequest request,
                HttpServletResponse response,
                AccessDeniedException accessDeniedException) -> {
            bearerAccessDeniedHandler.handle(request, response, accessDeniedException);
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            boolean suspended = authentication != null
                    && authentication.getAuthorities().stream()
                            .anyMatch(a ->
                                    TenantAuthenticationManagerResolver.ROLE_TENANT_SUSPENDED.equals(a.getAuthority()));
            audit(
                    suspended ? "access.denied.tenant-suspended" : "access.denied",
                    HttpStatus.FORBIDDEN.value(),
                    AuditActor.current(request),
                    request);
            if (suspended) {
                writeProblem(
                        request,
                        response,
                        HttpStatus.FORBIDDEN,
                        ProblemTypes.TENANT_SUSPENDED,
                        "Tenant Suspended",
                        "Tenant is suspended.");
            } else {
                writeProblem(
                        request,
                        response,
                        HttpStatus.FORBIDDEN,
                        ProblemTypes.FORBIDDEN,
                        "Forbidden",
                        "Access is denied.");
            }
        };
    }

    AuthenticationEntryPoint forbiddenEntryPoint() {
        return (HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) -> {
            response.setStatus(HttpStatus.FORBIDDEN.value());
            writeProblem(
                    request, response, HttpStatus.FORBIDDEN, ProblemTypes.FORBIDDEN, "Forbidden", "Access is denied.");
        };
    }

    private void audit(String action, int status, AuditActor actor, HttpServletRequest request) {
        String path = request.getRequestURI();
        Matcher tenant = TENANT_PATH.matcher(path);
        auditLog.record(new AuditEvent(
                action, AuditOutcome.fromStatus(status), status, actor, tenant.find() ? tenant.group(1) : null, path));
    }

    private void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpStatus status,
            URI type,
            String title,
            String detail)
            throws IOException, ServletException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));

        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        jsonMapper.writeValue(response.getOutputStream(), problem);
    }
}
