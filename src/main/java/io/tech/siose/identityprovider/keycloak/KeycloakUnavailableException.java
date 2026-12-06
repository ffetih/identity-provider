package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.IdentityBackendUnavailableException;

/** Keycloak (Admin API or token endpoint) could not be reached; carries the I/O failure as cause. */
class KeycloakUnavailableException extends IdentityBackendUnavailableException {

    KeycloakUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
