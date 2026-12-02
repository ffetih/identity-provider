package io.tech.siose.identityprovider.keycloak;

class KeycloakAdminException extends RuntimeException {

    KeycloakAdminException(String message) {
        super(message);
    }

    KeycloakAdminException(String message, Throwable cause) {
        super(message, cause);
    }
}
