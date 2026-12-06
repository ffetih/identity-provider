package io.tech.siose.identityprovider.client;

public class ClientNotFoundException extends RuntimeException {

    public ClientNotFoundException(String clientId) {
        super("Client '" + clientId + "' was not found");
    }
}
