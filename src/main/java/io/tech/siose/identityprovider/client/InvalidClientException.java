package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.api.DomainValidationException;

public class InvalidClientException extends DomainValidationException {

    public InvalidClientException(String message) {
        super("client", message);
    }
}
