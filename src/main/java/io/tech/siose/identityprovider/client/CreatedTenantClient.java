package io.tech.siose.identityprovider.client;

import java.util.Objects;

public record CreatedTenantClient(TenantClient client, String clientSecret) {

    public CreatedTenantClient {
        Objects.requireNonNull(client, "client must not be null");
        if (client.type().isConfidential() && (clientSecret == null || clientSecret.isBlank())) {
            throw new IllegalArgumentException("Confidential client must have a non-blank clientSecret");
        }
        if (!client.type().isConfidential() && clientSecret != null) {
            throw new IllegalArgumentException("Public client must not have a clientSecret");
        }
    }

    // Never expose clientSecret if logged (invariant I10).
    @Override
    public String toString() {
        return "CreatedTenantClient[client=" + client + "]";
    }
}
