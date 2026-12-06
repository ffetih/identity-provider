package io.tech.siose.identityprovider.security;

import io.tech.siose.identityprovider.api.ProblemTypes;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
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

    private final JsonMapper jsonMapper;
    private final AuthenticationEntryPoint bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
    private final AccessDeniedHandler bearerAccessDeniedHandler = new BearerTokenAccessDeniedHandler();

    ProblemDetailSecurityHandlers(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    AuthenticationEntryPoint bearerAuthenticationEntryPoint() {
        return (HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) -> {
            bearerEntryPoint.commence(request, response, authException);
            HttpStatus status = HttpStatus.resolve(response.getStatus());
            if (status == null) {
                status = HttpStatus.UNAUTHORIZED;
                response.setStatus(status.value());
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
