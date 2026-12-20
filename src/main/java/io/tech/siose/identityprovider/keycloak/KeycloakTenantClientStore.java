package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.client.ClientAlreadyExistsException;
import io.tech.siose.identityprovider.client.ClientId;
import io.tech.siose.identityprovider.client.ClientNotFoundException;
import io.tech.siose.identityprovider.client.ClientSecret;
import io.tech.siose.identityprovider.client.CreatedTenantClient;
import io.tech.siose.identityprovider.client.InvalidClientIdException;
import io.tech.siose.identityprovider.client.InvalidRedirectUriException;
import io.tech.siose.identityprovider.client.RedirectUri;
import io.tech.siose.identityprovider.client.TenantClient;
import io.tech.siose.identityprovider.client.TenantClientStore;
import io.tech.siose.identityprovider.client.TenantClientType;
import io.tech.siose.identityprovider.keycloak.KeycloakAdminApi.TenantClientPayload;
import io.tech.siose.identityprovider.tenant.TenantId;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link TenantClientStore} backed by Keycloak realm clients. Enforces management-client hiding
 * (I7), built-in client filtering (I11), and password/implicit flow prohibition (I8).
 */
class KeycloakTenantClientStore implements TenantClientStore {

    static final String ATTR_MANAGED = "identity-provider.managed";
    static final String ATTR_CLIENT_TYPE = "identity-provider.client-type";
    static final String ATTR_PKCE_METHOD = "pkce.code.challenge.method";
    // Keycloak shorthand for "the origins of this client's redirect URIs".
    static final String WEB_ORIGINS_FROM_REDIRECTS = "+";
    // Keycloak stores multi-valued client attributes joined by "##". RedirectUri forbids fragments,
    // so a valid URI can never contain '#' and splitting on "##" is safe.
    static final String ATTR_POST_LOGOUT_REDIRECT_URIS = "post.logout.redirect.uris";
    private static final String MULTI_VALUE_SEPARATOR = "##";

    private static final Logger log = LoggerFactory.getLogger(KeycloakTenantClientStore.class);
    private static final int SECRET_BYTES = 32;

    private final KeycloakAdminApi adminApi;
    private final SecureRandom secureRandom = new SecureRandom();

    KeycloakTenantClientStore(KeycloakAdminApi adminApi) {
        this.adminApi = Objects.requireNonNull(adminApi, "adminApi must not be null");
    }

    @Override
    public Optional<TenantClient> find(TenantId tenantId, ClientId clientId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(clientId, "clientId must not be null");
        if (clientId.isProtectedManagementClient()) {
            return Optional.empty();
        }
        return adminApi.findClient(tenantId.value(), clientId.value())
                .filter(KeycloakTenantClientStore::isManagedTenantClient)
                .map(client -> toTenantClient(clientId, client));
    }

    @Override
    public List<TenantClient> findAll(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return adminApi.listClients(tenantId.value()).stream()
                .filter(KeycloakTenantClientStore::isManagedTenantClient)
                .flatMap(client -> toTenantClientOrSkip(tenantId, client).stream())
                .toList();
    }

    @Override
    public CreatedTenantClient create(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            TenantClientType type,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris) {
        String secret = type.isConfidential() ? generateSecret() : null;
        TenantClientPayload payload =
                buildPayload(clientId, displayName, type, true, redirectUris, postLogoutRedirectUris, secret, Map.of());
        ClientRepresentation created;
        try {
            created = adminApi.createTenantClient(tenantId.value(), payload);
        } catch (KeycloakConflictException ex) {
            throw new ClientAlreadyExistsException(clientId.value());
        }
        return new CreatedTenantClient(toTenantClient(clientId, created), secret);
    }

    @Override
    public TenantClient update(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            boolean enabled,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris) {
        ClientRepresentation existing = requireManagedClient(tenantId, clientId);
        TenantClientType type = parseClientType(clientId, existing.attributes().get(ATTR_CLIENT_TYPE));
        // secret=null is omitted from JSON so Keycloak preserves the existing client secret.
        TenantClientPayload payload = buildPayload(
                clientId,
                displayName,
                type,
                enabled,
                redirectUris,
                postLogoutRedirectUris,
                null,
                existing.attributes());
        ClientRepresentation updated = adminApi.updateTenantClient(tenantId.value(), existing.id(), payload);
        return toTenantClient(clientId, updated);
    }

    @Override
    public void delete(TenantId tenantId, ClientId clientId) {
        ClientRepresentation existing = requireManagedClient(tenantId, clientId);
        adminApi.deleteClient(tenantId.value(), existing.id());
    }

    @Override
    public ClientSecret rotateSecret(TenantId tenantId, ClientId clientId) {
        ClientRepresentation existing = requireManagedClient(tenantId, clientId);
        TenantClientType type = parseClientType(clientId, existing.attributes().get(ATTR_CLIENT_TYPE));
        String newSecret = generateSecret();
        List<RedirectUri> redirectUris =
                existing.redirectUris().stream().map(RedirectUri::new).toList();
        String displayName =
                (existing.name() == null || existing.name().isBlank()) ? clientId.value() : existing.name();

        TenantClientPayload payload = buildPayload(
                clientId,
                displayName,
                type,
                existing.enabled(),
                redirectUris,
                postLogoutRedirectUris(existing),
                newSecret,
                existing.attributes());
        adminApi.updateTenantClient(tenantId.value(), existing.id(), payload);
        return new ClientSecret(clientId, newSecret);
    }

    private ClientRepresentation requireManagedClient(TenantId tenantId, ClientId clientId) {
        return adminApi.findClient(tenantId.value(), clientId.value())
                .filter(KeycloakTenantClientStore::isManagedTenantClient)
                .orElseThrow(() -> new ClientNotFoundException(clientId.value()));
    }

    private static boolean isManagedTenantClient(ClientRepresentation client) {
        return "true".equals(client.attributes().get(ATTR_MANAGED))
                && !ClientId.isProtectedManagementClient(client.clientId());
    }

    // Invariant I8: directAccessGrantsEnabled and implicitFlowEnabled are ALWAYS false.
    private static TenantClientPayload buildPayload(
            ClientId clientId,
            String displayName,
            TenantClientType type,
            boolean enabled,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris,
            String secret,
            Map<String, String> existingAttributes) {
        Map<String, String> attributes = new HashMap<>(existingAttributes);
        attributes.put(ATTR_MANAGED, "true");
        attributes.put(ATTR_CLIENT_TYPE, type.name());
        // Always sent, empty when there are none, so an update can clear the list.
        String joinedLogoutUris = postLogoutRedirectUris.stream()
                .map(RedirectUri::value)
                .collect(Collectors.joining(MULTI_VALUE_SEPARATOR));
        attributes.put(ATTR_POST_LOGOUT_REDIRECT_URIS, joinedLogoutUris);
        if (type == TenantClientType.PUBLIC_PKCE) {
            attributes.put(ATTR_PKCE_METHOD, "S256");
        }

        boolean publicClient = !type.isConfidential();
        String authenticatorType = publicClient ? null : "client-secret";
        boolean serviceAccountsEnabled = type == TenantClientType.SERVICE_M2M;
        boolean standardFlowEnabled = type != TenantClientType.SERVICE_M2M;
        List<String> uris = redirectUris.stream().map(RedirectUri::value).toList();
        // A public client exchanges the code for tokens from the browser, so Keycloak must answer that
        // cross-origin call with CORS headers. "+" allows exactly the redirect URI origins, nothing more.
        // Confidential and M2M clients call Keycloak server-side and get none. Always sent, so an update
        // keeps Keycloak in line with the type.
        List<String> webOrigins =
                type == TenantClientType.PUBLIC_PKCE ? List.of(WEB_ORIGINS_FROM_REDIRECTS) : List.of();

        return new TenantClientPayload(
                clientId.value(),
                displayName,
                "openid-connect",
                enabled,
                publicClient,
                authenticatorType,
                secret,
                serviceAccountsEnabled,
                standardFlowEnabled,
                false,
                false,
                uris,
                webOrigins,
                attributes);
    }

    private Optional<TenantClient> toTenantClientOrSkip(TenantId tenantId, ClientRepresentation client) {
        try {
            return Optional.of(toTenantClient(new ClientId(client.clientId()), client));
        } catch (InvalidClientIdException | InvalidRedirectUriException | KeycloakAdminException ex) {
            log.warn(
                    "Skipping malformed managed client '{}' in tenant '{}': {}",
                    client.clientId(),
                    tenantId.value(),
                    ex.getMessage());
            return Optional.empty();
        }
    }

    private static TenantClient toTenantClient(ClientId clientId, ClientRepresentation client) {
        String displayName = (client.name() == null || client.name().isBlank()) ? clientId.value() : client.name();
        TenantClientType type = parseClientType(clientId, client.attributes().get(ATTR_CLIENT_TYPE));
        List<RedirectUri> uris =
                client.redirectUris().stream().map(RedirectUri::new).toList();
        return new TenantClient(clientId, displayName, type, client.enabled(), uris, postLogoutRedirectUris(client));
    }

    private static List<RedirectUri> postLogoutRedirectUris(ClientRepresentation client) {
        String raw = client.attributes().get(ATTR_POST_LOGOUT_REDIRECT_URIS);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(MULTI_VALUE_SEPARATOR))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(RedirectUri::new)
                .toList();
    }

    private static TenantClientType parseClientType(ClientId clientId, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new KeycloakAdminException(
                    "Missing '" + ATTR_CLIENT_TYPE + "' attribute on client '" + clientId + "'");
        }
        try {
            return TenantClientType.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            throw new KeycloakAdminException(
                    "Invalid '" + ATTR_CLIENT_TYPE + "' attribute '" + raw + "' on client '" + clientId + "'", ex);
        }
    }

    private String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
