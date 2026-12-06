package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceNotFoundException;

public class ClientNotFoundException extends ResourceNotFoundException {

    public ClientNotFoundException(String clientId) {
        super(ProblemTypes.CLIENT_NOT_FOUND, "Client Not Found", "Client '" + clientId + "' was not found");
    }
}
