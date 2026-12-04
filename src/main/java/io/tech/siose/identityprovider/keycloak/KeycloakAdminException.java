package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.api.IdentityBackendException;

class KeycloakAdminException extends IdentityBackendException {

    KeycloakAdminException(String message) {
        super(message);
    }

    KeycloakAdminException(String message, Throwable cause) {
        super(message, cause);
    }
}
