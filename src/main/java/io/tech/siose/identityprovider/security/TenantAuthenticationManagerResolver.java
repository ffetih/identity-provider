package io.tech.siose.identityprovider.security;

import com.nimbusds.jwt.SignedJWT;
import io.tech.siose.identityprovider.tenant.IdentityBackendException;
import io.tech.siose.identityprovider.tenant.InvalidTenantIdException;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import jakarta.servlet.http.HttpServletRequest;
import java.text.ParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.RestOperations;

/**
 * Resolves a path-bound {@link AuthenticationManager} for {@code /v1/tenants/{tenantId}/**}
 * (ADR-0006, I5, I9).
 */
class TenantAuthenticationManagerResolver implements AuthenticationManagerResolver<HttpServletRequest> {

    static final String TENANT_API_AUDIENCE = "identity-provider-tenant-api";
    static final String MANAGEMENT_CLIENT_ID = "tenant-management";
    static final String REQUIRED_TOKEN_TYPE = "Bearer";
    static final String ROLE_TENANT_MANAGEMENT = "ROLE_tenant_management";
    static final String ROLE_TENANT_SUSPENDED = "ROLE_tenant_suspended";

    private static final String TENANTS_PREFIX = "/v1/tenants/";

    private final TenantStore tenantStore;
    private final String issuerBaseUrl;
    private final Function<TenantId, JwtDecoder> decoderFactory;
    private final ConcurrentMap<String, JwtDecoder> decoders = new ConcurrentHashMap<>();

    TenantAuthenticationManagerResolver(
            TenantStore tenantStore, String issuerBaseUrl, String keycloakBaseUrl, RestOperations jwksClient) {
        this(
                tenantStore,
                issuerBaseUrl,
                id -> buildJwtDecoder(
                        id, stripTrailingSlashes(issuerBaseUrl), stripTrailingSlashes(keycloakBaseUrl), jwksClient));
    }

    TenantAuthenticationManagerResolver(
            TenantStore tenantStore, String issuerBaseUrl, Function<TenantId, JwtDecoder> decoderFactory) {
        this.tenantStore = Objects.requireNonNull(tenantStore, "tenantStore must not be null");
        this.issuerBaseUrl =
                stripTrailingSlashes(Objects.requireNonNull(issuerBaseUrl, "issuerBaseUrl must not be null"));
        this.decoderFactory = Objects.requireNonNull(decoderFactory, "decoderFactory must not be null");
    }

    @Override
    public AuthenticationManager resolve(HttpServletRequest request) {
        Optional<TenantId> tenantId = extractTenantId(request.getRequestURI());
        if (tenantId.isEmpty()) {
            return authentication -> {
                throw new InvalidBearerTokenException("Invalid tenant");
            };
        }
        TenantId id = tenantId.get();
        return authentication -> authenticateTenant(id, authentication);
    }

    private JwtAuthenticationToken authenticateTenant(TenantId tenantId, Authentication authentication) {
        if (!(authentication instanceof BearerTokenAuthenticationToken bearer)) {
            throw new InvalidBearerTokenException("Bearer token is required");
        }
        String rawToken = bearer.getToken();
        String expectedIssuer = issuerFor(tenantId);

        // Step 2 (ADR-0006): cheap pre-filter before any Keycloak lookup.
        // The unverified iss is used ONLY for early rejection, never to choose a decoder or grant access.
        String unverifiedIssuer = parseUnverifiedIssuer(rawToken);
        if (!expectedIssuer.equals(unverifiedIssuer)) {
            throw new InvalidBearerTokenException("Token issuer does not match tenant");
        }

        // Step 3 (ADR-0006): single TenantStore.find per request (serves both existence gate and I9 check).
        // An engine failure here says nothing about the token: answer 503, not 401 (ADR-0009).
        Optional<Tenant> found;
        try {
            found = tenantStore.find(tenantId);
        } catch (IdentityBackendException ex) {
            throw new IdentityBackendAuthenticationException("Tenant lookup failed", ex);
        }
        Tenant tenant = found.filter(candidate -> candidate.status() != TenantStatus.PROVISIONING)
                .orElseThrow(() -> new InvalidBearerTokenException("Unknown tenant"));

        // Step 4 (ADR-0006): cryptographic and claim verification via path-bound cached JwtDecoder.
        // BackendAwareJwtDecoder turns a JWKS fetch failure into 503; bad tokens stay BadJwtException (401).
        JwtDecoder decoder = decoders.computeIfAbsent(
                tenantId.value(), ignored -> new BackendAwareJwtDecoder(decoderFactory.apply(tenantId)));
        Jwt jwt;
        try {
            jwt = decoder.decode(rawToken);
        } catch (JwtException ex) {
            throw new InvalidBearerTokenException(ex.getMessage(), ex);
        }

        // Step 5 (ADR-0006): immediate I9 status check after JWT verification.
        // Active tenants get ROLE_tenant_management; suspended tenants get ROLE_tenant_suspended so
        // AuthorizationFilter + ExceptionTranslationFilter return 403 tenant-suspended.
        String authority = tenant.status() == TenantStatus.ACTIVE ? ROLE_TENANT_MANAGEMENT : ROLE_TENANT_SUSPENDED;
        return new TenantAuthentication(jwt, tenant, List.of(new SimpleGrantedAuthority(authority)));
    }

    static OAuth2TokenValidator<Jwt> tenantJwtValidator(
            String expectedIssuer, String expectedAudience, String expectedClientId) {
        OAuth2TokenValidator<Jwt> withIssuer = JwtValidators.createDefaultWithIssuer(expectedIssuer);
        OAuth2TokenValidator<Jwt> withAudience =
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(expectedAudience));
        OAuth2TokenValidator<Jwt> withAzp = new JwtClaimValidator<String>("azp", azp -> expectedClientId.equals(azp));
        OAuth2TokenValidator<Jwt> withTyp =
                new JwtClaimValidator<String>("typ", typ -> REQUIRED_TOKEN_TYPE.equals(typ));
        return new DelegatingOAuth2TokenValidator<>(withIssuer, withAudience, withAzp, withTyp);
    }

    private static JwtDecoder buildJwtDecoder(
            TenantId tenantId, String issuerBaseUrl, String keycloakBaseUrl, RestOperations jwksClient) {
        String jwkSetUri = keycloakBaseUrl + "/realms/" + tenantId.value() + "/protocol/openid-connect/certs";
        String expectedIssuer = issuerBaseUrl + "/realms/" + tenantId.value();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .restOperations(jwksClient)
                .build();
        decoder.setJwtValidator(tenantJwtValidator(expectedIssuer, TENANT_API_AUDIENCE, MANAGEMENT_CLIENT_ID));
        return decoder;
    }

    private String issuerFor(TenantId tenantId) {
        return issuerBaseUrl + "/realms/" + tenantId.value();
    }

    private static Optional<TenantId> extractTenantId(String requestUri) {
        if (requestUri == null || !requestUri.startsWith(TENANTS_PREFIX)) {
            return Optional.empty();
        }
        String rest = requestUri.substring(TENANTS_PREFIX.length());
        int slash = rest.indexOf('/');
        String segment = slash >= 0 ? rest.substring(0, slash) : rest;
        try {
            return Optional.of(new TenantId(segment));
        } catch (InvalidTenantIdException ex) {
            return Optional.empty();
        }
    }

    private static String parseUnverifiedIssuer(String rawToken) {
        try {
            return SignedJWT.parse(rawToken).getJWTClaimsSet().getIssuer();
        } catch (ParseException ex) {
            return null;
        }
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
