package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class PublicClientSecretException extends ResourceConflictException {

    public PublicClientSecretException(String clientId) {
        super(
                "public-client-secret",
                "Public Client Has No Secret",
                "Client '" + clientId + "' is a public client and has no client secret to rotate");
    }
}
