package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidRedirectUriException extends DomainValidationException {

    public InvalidRedirectUriException(String message) {
        super("redirectUris", message);
    }

    public InvalidRedirectUriException(String message, Throwable cause) {
        super("redirectUris", message, cause);
    }
}
