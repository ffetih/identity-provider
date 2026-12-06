package io.tech.siose.identityprovider.keycloak;

/**
 * Thrown when the Keycloak Admin REST API responds with HTTP 400 Bad Request. {@code field} is the
 * attribute Keycloak named in its error (for example {@code firstName} for a user-profile
 * violation), or {@code null} when the error names none.
 */
class KeycloakBadRequestException extends KeycloakAdminException {

    private final String field;

    KeycloakBadRequestException(String message, String field) {
        super(message);
        this.field = field;
    }

    String field() {
        return field;
    }
}
