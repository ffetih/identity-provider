package io.tech.siose.identityprovider.keycloak;

/** Thrown when the Keycloak Admin REST API responds with HTTP 409 Conflict. */
class KeycloakConflictException extends KeycloakAdminException {

    KeycloakConflictException(String message) {
        super(message);
    }
}
