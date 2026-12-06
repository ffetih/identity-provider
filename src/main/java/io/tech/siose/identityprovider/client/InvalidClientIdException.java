package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.api.DomainValidationException;

public class InvalidClientIdException extends DomainValidationException {

    public InvalidClientIdException(String message) {
        super("clientId", message);
    }
}
