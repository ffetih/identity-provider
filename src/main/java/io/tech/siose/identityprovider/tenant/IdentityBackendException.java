package io.tech.siose.identityprovider.tenant;

public class IdentityBackendException extends RuntimeException {

    protected IdentityBackendException(String message) {
        super(message);
    }

    protected IdentityBackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
