package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceConflictException;

public class PublicClientSecretException extends ResourceConflictException {

    public PublicClientSecretException(String clientId) {
        super(
                ProblemTypes.PUBLIC_CLIENT_SECRET,
                "Public Client Has No Secret",
                "Client '" + clientId + "' is a public client and has no client secret to rotate");
    }
}
