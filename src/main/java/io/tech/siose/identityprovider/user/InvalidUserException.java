package io.tech.siose.identityprovider.user;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidUserException extends DomainValidationException {

    public InvalidUserException(String field, String message) {
        super(field, message);
    }
}
