package io.tech.siose.identityprovider.keycloak;

public final class KeycloakTestExceptions {

    private KeycloakTestExceptions() {}

    public static RuntimeException adminException(String message) {
        return new KeycloakAdminException(message);
    }

    public static RuntimeException tokenException(String message) {
        return new KeycloakTokenException(message);
    }
}
