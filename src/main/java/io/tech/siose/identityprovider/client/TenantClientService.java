package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Domain service for tenant-scoped OIDC clients, enforcing management-client protection (I7),
 * redirect URI rules (plan §4.4), and flow/type invariants (I8).
 */
public class TenantClientService {

    private final TenantClientStore store;

    public TenantClientService(TenantClientStore store) {
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    public List<TenantClient> list(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return store.findAll(tenantId).stream()
                .filter(client -> !client.clientId().isProtectedManagementClient())
                .sorted(Comparator.comparing(client -> client.clientId().value()))
                .toList();
    }

    public TenantClient get(TenantId tenantId, ClientId clientId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        guardNotProtected(clientId);
        return store.find(tenantId, clientId).orElseThrow(() -> new ClientNotFoundException(clientId.value()));
    }

    public CreatedTenantClient create(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            TenantClientType type,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        guardNotProtected(clientId);
        requireNotBlank(displayName, "displayName");
        Objects.requireNonNull(type, "type must not be null");
        List<RedirectUri> validatedUris = validateRedirectUris(type, redirectUris);
        List<RedirectUri> validatedLogoutUris = validatePostLogoutRedirectUris(type, postLogoutRedirectUris);

        if (store.find(tenantId, clientId).isPresent()) {
            throw new ClientAlreadyExistsException(clientId.value());
        }
        return store.create(tenantId, clientId, displayName, type, validatedUris, validatedLogoutUris);
    }

    /** Replaces the display name, enabled flag, and both URI lists (a missing list clears it). */
    public TenantClient update(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            boolean enabled,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        guardNotProtected(clientId);
        requireNotBlank(displayName, "displayName");

        TenantClient existing =
                store.find(tenantId, clientId).orElseThrow(() -> new ClientNotFoundException(clientId.value()));
        List<RedirectUri> validatedUris = validateRedirectUris(existing.type(), redirectUris);
        List<RedirectUri> validatedLogoutUris = validatePostLogoutRedirectUris(existing.type(), postLogoutRedirectUris);
        return store.update(tenantId, clientId, displayName, enabled, validatedUris, validatedLogoutUris);
    }

    public void delete(TenantId tenantId, ClientId clientId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        guardNotProtected(clientId);
        if (store.find(tenantId, clientId).isEmpty()) {
            throw new ClientNotFoundException(clientId.value());
        }
        store.delete(tenantId, clientId);
    }

    public ClientSecret rotateSecret(TenantId tenantId, ClientId clientId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        guardNotProtected(clientId);
        TenantClient existing =
                store.find(tenantId, clientId).orElseThrow(() -> new ClientNotFoundException(clientId.value()));
        if (!existing.type().isConfidential()) {
            throw new PublicClientSecretException(clientId.value());
        }
        return store.rotateSecret(tenantId, clientId);
    }

    private static void guardNotProtected(ClientId clientId) {
        Objects.requireNonNull(clientId, "clientId must not be null");
        if (clientId.isProtectedManagementClient()) {
            throw new ProtectedClientException(clientId.value());
        }
    }

    private static List<RedirectUri> validateRedirectUris(TenantClientType type, List<RedirectUri> redirectUris) {
        List<RedirectUri> safe = redirectUris == null ? List.of() : List.copyOf(redirectUris);
        if (type.requiresRedirectUris() && safe.isEmpty()) {
            throw new InvalidRedirectUriException("Client type " + type + " requires at least one valid redirectUri");
        }
        if (!type.requiresRedirectUris() && !safe.isEmpty()) {
            throw new InvalidRedirectUriException("Client type " + type + " does not accept redirectUris");
        }
        return safe;
    }

    // Only clients that sign users in (redirect-based types) can send them anywhere after logout.
    private static List<RedirectUri> validatePostLogoutRedirectUris(
            TenantClientType type, List<RedirectUri> postLogoutRedirectUris) {
        List<RedirectUri> safe = postLogoutRedirectUris == null ? List.of() : List.copyOf(postLogoutRedirectUris);
        if (!type.requiresRedirectUris() && !safe.isEmpty()) {
            throw new InvalidRedirectUriException(
                    "postLogoutRedirectUris", "Client type " + type + " does not accept postLogoutRedirectUris", null);
        }
        return safe;
    }

    private static void requireNotBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidClientException(field + " must not be blank");
        }
    }
}
