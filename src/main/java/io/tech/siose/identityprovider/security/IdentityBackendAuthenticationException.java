package io.tech.siose.identityprovider.security;

import org.springframework.security.core.AuthenticationException;

/**
 * Authentication could not be decided because the identity engine failed: the tenant lookup or the
 * signing-key (JWKS) fetch did not work. The token may be perfectly valid, so this is answered with
 * {@code 503} and {@code Retry-After}, not {@code 401} (ADR-0009).
 *
 * <p>It extends {@link AuthenticationException} directly, not {@code AuthenticationServiceException},
 * so the bearer-token filter hands it to the entry point instead of rethrowing it.
 */
class IdentityBackendAuthenticationException extends AuthenticationException {

    IdentityBackendAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
