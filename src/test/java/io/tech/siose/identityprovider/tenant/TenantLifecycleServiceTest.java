package io.tech.siose.identityprovider.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Verifies suspend and activate transitions, idempotency, and ADR-0005 PROVISIONING gate protection. */
@DisplayName("Tenant lifecycle service: suspend and activate (ADR-0005)")
class TenantLifecycleServiceTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-06T00:00:00Z");

    @Test
    @DisplayName("Suspends an ACTIVE tenant and reactivates a SUSPENDED tenant")
    void suspendsAndActivatesReadyTenant() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com/");

        TenantSummary suspended = service.suspend(new TenantId("acme"));
        assertThat(suspended.tenant().status()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(suspended.issuer()).isEqualTo("https://auth.example.com/realms/acme");

        TenantSummary activated = service.activate(new TenantId("acme"));
        assertThat(activated.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(store.setEnabledCalls).containsExactly(false, true);
    }

    @Test
    @DisplayName("Suspend on SUSPENDED and activate on ACTIVE are idempotent no-ops")
    void suspendAndActivateAreIdempotent() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com");

        assertThat(service.activate(new TenantId("acme")).tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(store.setEnabledCalls).isEmpty();

        service.suspend(new TenantId("acme"));
        store.setEnabledCalls.clear();

        assertThat(service.suspend(new TenantId("acme")).tenant().status()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(store.setEnabledCalls).isEmpty();
    }

    @Test
    @DisplayName("Refuses suspend and activate for a PROVISIONING tenant with 409 without touching enabled (ADR-0005)")
    void refusesProvisioningTenant() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.PROVISIONING, CREATED_AT));
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com");

        assertThatThrownBy(() -> service.suspend(new TenantId("acme"))).isInstanceOf(TenantNotReadyException.class);
        assertThatThrownBy(() -> service.activate(new TenantId("acme"))).isInstanceOf(TenantNotReadyException.class);
        assertThat(store.setEnabledCalls).isEmpty();
    }

    @Test
    @DisplayName("Rejects suspend and activate for a missing tenant with 404")
    void rejectsMissingTenant() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com");

        assertThatThrownBy(() -> service.suspend(new TenantId("missing"))).isInstanceOf(TenantNotFoundException.class);
        assertThatThrownBy(() -> service.activate(new TenantId("missing"))).isInstanceOf(TenantNotFoundException.class);
    }

    @Test
    @DisplayName("Rotates management credentials for ACTIVE and SUSPENDED tenants")
    void rotatesCredentialsForActiveAndSuspendedTenants() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com");

        ManagementCredential first = service.rotateCredentials(new TenantId("acme"));
        service.suspend(new TenantId("acme"));
        ManagementCredential second = service.rotateCredentials(new TenantId("acme"));

        assertThat(first.clientId()).isEqualTo("tenant-management");
        assertThat(second.clientSecret()).isNotEqualTo(first.clientSecret());
    }

    @Test
    @DisplayName("Refuses credential rotation for PROVISIONING (409) and missing (404) tenants")
    void refusesRotationForProvisioningAndMissingTenants() {
        FakeLifecycleStore store = new FakeLifecycleStore();
        store.put(new Tenant(new TenantId("prov"), "Prov Co", TenantStatus.PROVISIONING, CREATED_AT));
        TenantLifecycleService service = new TenantLifecycleService(store, "https://auth.example.com");

        assertThatThrownBy(() -> service.rotateCredentials(new TenantId("prov")))
                .isInstanceOf(TenantNotReadyException.class);
        assertThatThrownBy(() -> service.rotateCredentials(new TenantId("missing")))
                .isInstanceOf(TenantNotFoundException.class);
        assertThat(store.rotateCounter).isZero();
    }

    private static final class FakeLifecycleStore implements TenantStore {

        private final Map<TenantId, Tenant> tenants = new HashMap<>();
        private final List<Boolean> setEnabledCalls = new ArrayList<>();

        void put(Tenant tenant) {
            tenants.put(tenant.id(), tenant);
        }

        @Override
        public Optional<Tenant> find(TenantId id) {
            return Optional.ofNullable(tenants.get(id));
        }

        @Override
        public List<Tenant> findAll() {
            return List.copyOf(tenants.values());
        }

        @Override
        public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ManagementCredential configure(TenantId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markReady(TenantId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setEnabled(TenantId id, boolean enabled) {
            setEnabledCalls.add(enabled);
            tenants.computeIfPresent(
                    id,
                    (k, current) -> new Tenant(
                            current.id(),
                            current.displayName(),
                            enabled ? TenantStatus.ACTIVE : TenantStatus.SUSPENDED,
                            current.createdAt()));
        }

        private int rotateCounter;

        @Override
        public ManagementCredential rotateManagementSecret(TenantId id) {
            return new ManagementCredential("tenant-management", "rotated-secret-" + (++rotateCounter));
        }
    }
}
