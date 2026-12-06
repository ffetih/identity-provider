package io.tech.siose.identityprovider.client;

public class InvalidClientIdException extends IllegalArgumentException {

    public InvalidClientIdException(String message) {
        super(message);
    }
}
