package io.tech.siose.identityprovider.keycloak;

public class KeycloakBootstrapException extends RuntimeException {

    KeycloakBootstrapException(String message) {
        super(message);
    }

    KeycloakBootstrapException(String message, Throwable cause) {
        super(message, cause);
    }
}
