package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidRoleException extends DomainValidationException {

    public InvalidRoleException(String field, String message) {
        super(field, message);
    }
}
