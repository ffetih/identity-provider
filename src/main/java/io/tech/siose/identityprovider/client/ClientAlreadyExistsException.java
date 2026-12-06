package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceConflictException;

public class ClientAlreadyExistsException extends ResourceConflictException {

    public ClientAlreadyExistsException(String clientId) {
        super(ProblemTypes.CLIENT_ALREADY_EXISTS, "Client Already Exists", "Client '" + clientId + "' already exists");
    }
}
