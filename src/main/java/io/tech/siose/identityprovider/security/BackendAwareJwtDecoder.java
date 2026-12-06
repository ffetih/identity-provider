package io.tech.siose.identityprovider.security;

import java.util.Objects;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Separates "this token is bad" from "the keys could not be fetched". Spring reports a bad token
 * (signature, claims, expiry, format) as {@link BadJwtException}, which stays a {@code 401}. Any other
 * {@link JwtException}, such as an unreachable JWKS endpoint, becomes
 * {@link IdentityBackendAuthenticationException}, answered with {@code 503} (ADR-0009).
 */
final class BackendAwareJwtDecoder implements JwtDecoder {

    private final JwtDecoder delegate;

    BackendAwareJwtDecoder(JwtDecoder delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
    }

    @Override
    public Jwt decode(String token) {
        try {
            return delegate.decode(token);
        } catch (BadJwtException ex) {
            throw ex;
        } catch (JwtException ex) {
            throw new IdentityBackendAuthenticationException("Token signing keys could not be fetched", ex);
        }
    }
}
