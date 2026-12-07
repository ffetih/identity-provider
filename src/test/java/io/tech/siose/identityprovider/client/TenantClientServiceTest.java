package io.tech.siose.identityprovider.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of {@link TenantClientService} covering CRUD, I7 management-client protection,
 * redirect URI requirements per client type, and public-client rotation refusal.
 */
@DisplayName("TenantClientService CRUD, I7 protection, and type rules")
class TenantClientServiceTest {

    private static final TenantId ACME = new TenantId("acme");
    private static final RedirectUri CALLBACK = new RedirectUri("https://app.acme.com/callback");

    @Test
    @DisplayName("Creates, lists (sorted), updates, rotates, and deletes managed clients")
    void fullCrudAndSorting() {
        FakeClientStore store = new FakeClientStore();
        TenantClientService service = new TenantClientService(store);

        CreatedTenantClient zeta = service.create(
                ACME, new ClientId("zeta-svc"), "Zeta Service", TenantClientType.SERVICE_M2M, List.of(), List.of());
        CreatedTenantClient alpha = service.create(
                ACME,
                new ClientId("alpha-web"),
                "Alpha Web",
                TenantClientType.WEB_CONFIDENTIAL,
                List.of(CALLBACK),
                List.of());
        CreatedTenantClient spa = service.create(
                ACME, new ClientId("beta-spa"), "Beta SPA", TenantClientType.PUBLIC_PKCE, List.of(CALLBACK), List.of());

        assertThat(zeta.clientSecret()).isNotBlank();
        assertThat(alpha.clientSecret()).isNotBlank();
        assertThat(spa.clientSecret()).isNull();

        assertThat(service.list(ACME))
                .extracting(c -> c.clientId().value())
                .containsExactly("alpha-web", "beta-spa", "zeta-svc");

        TenantClient updated = service.update(
                ACME,
                new ClientId("alpha-web"),
                "Alpha Web v2",
                false,
                List.of(new RedirectUri("https://v2.acme.com/cb")),
                List.of());
        assertThat(updated.displayName()).isEqualTo("Alpha Web v2");
        assertThat(updated.enabled()).isFalse();

        ClientSecret rotated = service.rotateSecret(ACME, new ClientId("alpha-web"));
        assertThat(rotated.clientSecret()).isNotEqualTo(alpha.clientSecret());

        service.delete(ACME, new ClientId("zeta-svc"));
        assertThatThrownBy(() -> service.get(ACME, new ClientId("zeta-svc")))
                .isInstanceOf(ClientNotFoundException.class);
    }

    @Test
    @DisplayName("Protects tenant-management against read, create, update, rotate, delete, and list (I7)")
    void protectsTenantManagementClientOnEveryOperation() {
        FakeClientStore store = new FakeClientStore();
        ClientId mgmt = new ClientId(ClientId.PROTECTED_MANAGEMENT_CLIENT);
        store.putRaw(new TenantClient(mgmt, "Management", TenantClientType.SERVICE_M2M, true, List.of()));
        TenantClientService service = new TenantClientService(store);

        assertThat(service.list(ACME)).isEmpty();
        assertThatThrownBy(() -> service.get(ACME, mgmt)).isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(
                        () -> service.create(ACME, mgmt, "Spoof", TenantClientType.SERVICE_M2M, List.of(), List.of()))
                .isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> service.update(ACME, mgmt, "Spoof", false, List.of(), List.of()))
                .isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> service.rotateSecret(ACME, mgmt)).isInstanceOf(ProtectedClientException.class);
        assertThatThrownBy(() -> service.delete(ACME, mgmt)).isInstanceOf(ProtectedClientException.class);
    }

    @Test
    @DisplayName("Enforces redirectUri rules per client type and rejects secret rotation for PUBLIC_PKCE")
    void enforcesRedirectUriRulesAndPublicClientRotation() {
        FakeClientStore store = new FakeClientStore();
        TenantClientService service = new TenantClientService(store);

        // WEB_CONFIDENTIAL and PUBLIC_PKCE require redirectUris
        assertThatThrownBy(() -> service.create(
                        ACME,
                        new ClientId("web-no-uri"),
                        "Web",
                        TenantClientType.WEB_CONFIDENTIAL,
                        List.of(),
                        List.of()))
                .isInstanceOf(InvalidRedirectUriException.class);
        assertThatThrownBy(() -> service.create(
                        ACME, new ClientId("spa-no-uri"), "SPA", TenantClientType.PUBLIC_PKCE, List.of(), List.of()))
                .isInstanceOf(InvalidRedirectUriException.class);

        // SERVICE_M2M forbids redirectUris
        assertThatThrownBy(() -> service.create(
                        ACME,
                        new ClientId("m2m-with-uri"),
                        "M2M",
                        TenantClientType.SERVICE_M2M,
                        List.of(CALLBACK),
                        List.of()))
                .isInstanceOf(InvalidRedirectUriException.class);

        // Duplicate clientId -> 409
        service.create(
                ACME, new ClientId("my-spa"), "My SPA", TenantClientType.PUBLIC_PKCE, List.of(CALLBACK), List.of());
        assertThatThrownBy(() -> service.create(
                        ACME,
                        new ClientId("my-spa"),
                        "My SPA",
                        TenantClientType.PUBLIC_PKCE,
                        List.of(CALLBACK),
                        List.of()))
                .isInstanceOf(ClientAlreadyExistsException.class);

        // Public client cannot rotate secret
        assertThatThrownBy(() -> service.rotateSecret(ACME, new ClientId("my-spa")))
                .isInstanceOf(PublicClientSecretException.class);
    }

    @Test
    @DisplayName("Rejects blank displayName with InvalidClientException")
    void rejectsBlankDisplayNameWithInvalidClientException() {
        FakeClientStore store = new FakeClientStore();
        TenantClientService service = new TenantClientService(store);

        assertThatThrownBy(() -> service.create(
                        ACME, new ClientId("blank-name"), "   ", TenantClientType.SERVICE_M2M, List.of(), List.of()))
                .isInstanceOf(InvalidClientException.class)
                .hasMessageContaining("displayName");
    }

    @Test
    @DisplayName(
            "Post-logout redirect URIs are kept for redirect-based clients, refused for M2M, and cleared by update")
    void postLogoutRedirectUrisFollowClientTypeRules() {
        FakeClientStore store = new FakeClientStore();
        TenantClientService service = new TenantClientService(store);
        RedirectUri home = new RedirectUri("https://app.acme.com/");

        CreatedTenantClient web = service.create(
                ACME,
                new ClientId("portal"),
                "Portal",
                TenantClientType.WEB_CONFIDENTIAL,
                List.of(CALLBACK),
                List.of(home));
        assertThat(web.client().postLogoutRedirectUris()).containsExactly(home);

        assertThatThrownBy(() -> service.create(
                        ACME, new ClientId("worker"), "Worker", TenantClientType.SERVICE_M2M, List.of(), List.of(home)))
                .isInstanceOfSatisfying(
                        InvalidRedirectUriException.class,
                        ex -> assertThat(ex.field()).isEqualTo("postLogoutRedirectUris"));

        TenantClient cleared = service.update(ACME, new ClientId("portal"), "Portal", true, List.of(CALLBACK), null);
        assertThat(cleared.postLogoutRedirectUris()).isEmpty();
    }

    private static final class FakeClientStore implements TenantClientStore {

        private final Map<ClientId, TenantClient> clients = new LinkedHashMap<>();
        private int secretCounter;

        void putRaw(TenantClient client) {
            clients.put(client.clientId(), client);
        }

        @Override
        public Optional<TenantClient> find(TenantId tenantId, ClientId clientId) {
            return Optional.ofNullable(clients.get(clientId));
        }

        @Override
        public List<TenantClient> findAll(TenantId tenantId) {
            return List.copyOf(clients.values());
        }

        @Override
        public CreatedTenantClient create(
                TenantId tenantId,
                ClientId clientId,
                String displayName,
                TenantClientType type,
                List<RedirectUri> redirectUris,
                List<RedirectUri> postLogoutRedirectUris) {
            TenantClient client =
                    new TenantClient(clientId, displayName, type, true, redirectUris, postLogoutRedirectUris);
            clients.put(clientId, client);
            String secret = type.isConfidential() ? "secret-" + (++secretCounter) : null;
            return new CreatedTenantClient(client, secret);
        }

        @Override
        public TenantClient update(
                TenantId tenantId,
                ClientId clientId,
                String displayName,
                boolean enabled,
                List<RedirectUri> redirectUris,
                List<RedirectUri> postLogoutRedirectUris) {
            TenantClient existing = clients.get(clientId);
            TenantClient updated = new TenantClient(
                    clientId, displayName, existing.type(), enabled, redirectUris, postLogoutRedirectUris);
            clients.put(clientId, updated);
            return updated;
        }

        @Override
        public void delete(TenantId tenantId, ClientId clientId) {
            clients.remove(clientId);
        }

        @Override
        public ClientSecret rotateSecret(TenantId tenantId, ClientId clientId) {
            return new ClientSecret(clientId, "secret-" + (++secretCounter));
        }
    }
}
