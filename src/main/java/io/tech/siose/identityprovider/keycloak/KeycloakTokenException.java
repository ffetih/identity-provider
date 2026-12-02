package io.tech.siose.identityprovider.keycloak;

class KeycloakTokenException extends RuntimeException {

    KeycloakTokenException(String message) {
        super(message);
    }

    KeycloakTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
