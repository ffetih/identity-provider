package io.tech.siose.identityprovider.client;

import java.util.List;
import java.util.Objects;

/**
 * A tenant's OIDC client. {@code postLogoutRedirectUris} are where the client may send users after
 * they sign out (OIDC RP-initiated logout); they follow the same rules as {@code redirectUris}.
 */
public record TenantClient(
        ClientId clientId,
        String displayName,
        TenantClientType type,
        boolean enabled,
        List<RedirectUri> redirectUris,
        List<RedirectUri> postLogoutRedirectUris) {

    public TenantClient {
        Objects.requireNonNull(clientId, "clientId must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new InvalidClientException("displayName must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        redirectUris = redirectUris == null ? List.of() : List.copyOf(redirectUris);
        postLogoutRedirectUris = postLogoutRedirectUris == null ? List.of() : List.copyOf(postLogoutRedirectUris);
    }

    /** A client without post-logout redirect URIs. */
    public TenantClient(
            ClientId clientId,
            String displayName,
            TenantClientType type,
            boolean enabled,
            List<RedirectUri> redirectUris) {
        this(clientId, displayName, type, enabled, redirectUris, List.of());
    }
}
