package io.tech.siose.identityprovider.security;

import io.tech.siose.identityprovider.tenant.Tenant;
import java.util.Collection;
import java.util.Objects;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * {@link JwtAuthenticationToken} carrying the {@link Tenant} loaded during authentication so
 * controllers reuse the single lookup and never trust a raw path variable directly (ADR-0006, I5).
 */
public class TenantAuthentication extends JwtAuthenticationToken {

    private final Tenant tenant;

    public TenantAuthentication(Jwt jwt, Tenant tenant, Collection<? extends GrantedAuthority> authorities) {
        super(jwt, authorities);
        this.tenant = Objects.requireNonNull(tenant, "tenant must not be null");
    }

    public Tenant tenant() {
        return tenant;
    }
}
