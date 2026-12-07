package io.tech.siose.identityprovider.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Who performed an audited action, taken from the validated token (ADR-0016).
 *
 * <p>The plane decides how the token is read: on {@code /v1/tenants/**} the caller is a tenant's
 * management client, identified by {@code azp}; on {@code /v1/operator/**} it is a human operator,
 * identified by {@code preferred_username} (falling back to {@code sub}). Reading the plane from
 * the path keeps this package independent of the security package.
 *
 * @param type {@code operator}, {@code tenant-client}, or {@code anonymous}
 * @param id the operator's username or the tenant client's id; {@code -} if unknown
 */
public record AuditActor(String type, String id) {

    public static final AuditActor ANONYMOUS = new AuditActor("anonymous", "-");

    /** The actor of the current request, or {@link #ANONYMOUS} if no token was accepted. */
    public static AuditActor current(HttpServletRequest request) {
        return from(SecurityContextHolder.getContext().getAuthentication(), request.getRequestURI());
    }

    static AuditActor from(Authentication authentication, String path) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            return ANONYMOUS;
        }
        if (path != null && path.startsWith("/v1/tenants/")) {
            return new AuditActor("tenant-client", orDash(jwt.getToken().getClaimAsString("azp")));
        }
        String username = jwt.getToken().getClaimAsString("preferred_username");
        return new AuditActor(
                "operator", orDash(username != null ? username : jwt.getToken().getSubject()));
    }

    private static String orDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
