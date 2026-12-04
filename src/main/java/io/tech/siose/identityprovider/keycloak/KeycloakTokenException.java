package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.IdentityBackendException;

class KeycloakTokenException extends IdentityBackendException {

    KeycloakTokenException(String message) {
        super(message);
    }

    KeycloakTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
