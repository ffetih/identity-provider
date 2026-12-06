package io.tech.siose.identityprovider.client;

import java.util.Objects;

public record ClientSecret(ClientId clientId, String clientSecret) {

    public ClientSecret {
        Objects.requireNonNull(clientId, "clientId must not be null");
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalArgumentException("clientSecret must not be blank");
        }
    }

    // Never expose clientSecret if logged (invariant I10).
    @Override
    public String toString() {
        return "ClientSecret[clientId=" + clientId + "]";
    }
}
