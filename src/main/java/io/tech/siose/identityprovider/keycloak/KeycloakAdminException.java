package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.IdentityBackendException;

class KeycloakAdminException extends IdentityBackendException {

    KeycloakAdminException(String message) {
        super(message);
    }

    KeycloakAdminException(String message, Throwable cause) {
        super(message, cause);
    }
}
