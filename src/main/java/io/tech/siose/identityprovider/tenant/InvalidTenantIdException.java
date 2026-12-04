package io.tech.siose.identityprovider.tenant;

public class InvalidTenantIdException extends IllegalArgumentException {

    public InvalidTenantIdException(String message) {
        super(message);
    }
}
