package io.tech.siose.identityprovider.client;

public class InvalidClientException extends IllegalArgumentException {

    public InvalidClientException(String message) {
        super(message);
    }
}
