package io.tech.siose.identityprovider.keycloak;

import java.net.ConnectException;

public final class KeycloakTestExceptions {

    private KeycloakTestExceptions() {}

    public static RuntimeException adminException(String message) {
        return new KeycloakAdminException(message);
    }

    public static RuntimeException tokenException(String message) {
        return new KeycloakTokenException(message);
    }

    public static RuntimeException unavailableException(String message) {
        return new KeycloakUnavailableException(message, new ConnectException("Connection refused"));
    }
}
