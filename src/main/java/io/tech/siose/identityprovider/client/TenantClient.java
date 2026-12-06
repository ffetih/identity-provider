package io.tech.siose.identityprovider.client;

import java.util.List;
import java.util.Objects;

public record TenantClient(
        ClientId clientId, String displayName, TenantClientType type, boolean enabled, List<RedirectUri> redirectUris) {

    public TenantClient {
        Objects.requireNonNull(clientId, "clientId must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        redirectUris = redirectUris == null ? List.of() : List.copyOf(redirectUris);
    }
}
