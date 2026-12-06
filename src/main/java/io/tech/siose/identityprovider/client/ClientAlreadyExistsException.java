package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class ClientAlreadyExistsException extends ResourceConflictException {

    public ClientAlreadyExistsException(String clientId) {
        super("client-already-exists", "Client Already Exists", "Client '" + clientId + "' already exists");
    }
}
