package io.tech.siose.identityprovider.client;

public class InvalidRedirectUriException extends IllegalArgumentException {

    public InvalidRedirectUriException(String message) {
        super(message);
    }

    public InvalidRedirectUriException(String message, Throwable cause) {
        super(message, cause);
    }
}
