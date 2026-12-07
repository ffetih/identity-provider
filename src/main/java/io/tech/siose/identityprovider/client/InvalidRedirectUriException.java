package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidRedirectUriException extends DomainValidationException {

    public InvalidRedirectUriException(String message) {
        super("redirectUris", message);
    }

    public InvalidRedirectUriException(String message, Throwable cause) {
        super("redirectUris", message, cause);
    }

    /** For URIs in a field other than {@code redirectUris}, such as {@code postLogoutRedirectUris}. */
    public InvalidRedirectUriException(String field, String message, Throwable cause) {
        super(field, message, cause);
    }
}
