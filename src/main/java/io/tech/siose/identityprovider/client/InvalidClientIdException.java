package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidClientIdException extends DomainValidationException {

    public InvalidClientIdException(String message) {
        super("clientId", message);
    }
}
