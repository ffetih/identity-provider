package io.tech.siose.identityprovider.client;

public class PublicClientSecretException extends RuntimeException {

    public PublicClientSecretException(String clientId) {
        super("Client '" + clientId + "' is a public client and has no client secret to rotate");
    }
}
