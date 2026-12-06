package io.tech.siose.identityprovider.client;

public class ClientAlreadyExistsException extends RuntimeException {

    public ClientAlreadyExistsException(String clientId) {
        super("Client '" + clientId + "' already exists");
    }
}
