package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.ResourceNotFoundException;

public class ClientNotFoundException extends ResourceNotFoundException {

    public ClientNotFoundException(String clientId) {
        super("client-not-found", "Client Not Found", "Client '" + clientId + "' was not found");
    }
}
