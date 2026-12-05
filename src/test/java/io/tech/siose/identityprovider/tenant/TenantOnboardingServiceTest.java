package io.tech.siose.identityprovider.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Verifies ADR-0005 resumable tenant onboarding and retry semantics using an in-memory TenantStore fake. */
@DisplayName("Tenant onboarding service (ADR-0005)")
class TenantOnboardingServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-04T18:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("Onboards a new tenant through createProvisioning -> configure -> markReady and returns ACTIVE")
    void onboardsNewTenantInOrder() {
        FakeTenantStore store = new FakeTenantStore();
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com/", FIXED_CLOCK);

        OnboardingResult result = service.onboard(new TenantId("acme"), "Acme Corp");

        assertThat(store.calls).containsExactly("createProvisioning", "configure", "markReady");
        assertThat(result.tenant().id().value()).isEqualTo("acme");
        assertThat(result.tenant().displayName()).isEqualTo("Acme Corp");
        assertThat(result.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(result.tenant().createdAt()).isEqualTo(FIXED_NOW);
        assertThat(result.issuer()).isEqualTo("https://auth.example.com/realms/acme");
        assertThat(result.credential().clientId()).isEqualTo("tenant-management");
        assertThat(result.credential().clientSecret()).isEqualTo("secret-1");
    }

    @Test
    @DisplayName("Rejects onboarding for an already ACTIVE tenant with 409 and changes nothing")
    void rejectsAlreadyActiveTenant() {
        FakeTenantStore store = new FakeTenantStore();
        store.putReady(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, FIXED_NOW);
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com", FIXED_CLOCK);

        assertThatThrownBy(() -> service.onboard(new TenantId("acme"), "Acme Corp"))
                .isInstanceOf(TenantAlreadyExistsException.class)
                .hasMessageContaining("acme");

        assertThat(store.calls).isEmpty();
        assertThat(store.find(new TenantId("acme")).orElseThrow().status()).isEqualTo(TenantStatus.ACTIVE);
    }

    @Test
    @DisplayName("Rejects onboarding for a SUSPENDED tenant with 409 and leaves it SUSPENDED")
    void rejectsSuspendedTenant() {
        FakeTenantStore store = new FakeTenantStore();
        store.putReady(new TenantId("acme"), "Acme Corp", TenantStatus.SUSPENDED, FIXED_NOW);
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com", FIXED_CLOCK);

        assertThatThrownBy(() -> service.onboard(new TenantId("acme"), "Acme Corp"))
                .isInstanceOf(TenantAlreadyExistsException.class)
                .hasMessageContaining("acme");

        assertThat(store.calls).isEmpty();
        assertThat(store.find(new TenantId("acme")).orElseThrow().status()).isEqualTo(TenantStatus.SUSPENDED);
    }

    @Test
    @DisplayName("Resumes a PROVISIONING tenant after configure fails and rotates to a new secret")
    void resumesAfterConfigureFailureWithNewSecret() {
        FakeTenantStore store = new FakeTenantStore();
        store.failNextConfigure = true;
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com", FIXED_CLOCK);

        assertThatThrownBy(() -> service.onboard(new TenantId("acme"), "Acme Corp"))
                .isInstanceOf(IdentityBackendException.class);

        String failedAttemptSecret = store.lastGeneratedSecret;
        assertThat(store.find(new TenantId("acme")).orElseThrow().status()).isEqualTo(TenantStatus.PROVISIONING);
        store.calls.clear();

        OnboardingResult resumed = service.onboard(new TenantId("acme"), "Different Name On Retry");

        assertThat(store.calls).containsExactly("configure", "markReady");
        assertThat(resumed.tenant().displayName()).isEqualTo("Acme Corp");
        assertThat(resumed.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(resumed.tenant().createdAt()).isEqualTo(FIXED_NOW);
        assertThat(resumed.credential().clientSecret()).isNotEqualTo(failedAttemptSecret);
    }

    @Test
    @DisplayName("Resumes a PROVISIONING tenant after markReady fails and rotates to a new secret")
    void resumesAfterMarkReadyFailureWithNewSecret() {
        FakeTenantStore store = new FakeTenantStore();
        store.failNextMarkReady = true;
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com", FIXED_CLOCK);

        assertThatThrownBy(() -> service.onboard(new TenantId("acme"), "Acme Corp"))
                .isInstanceOf(IdentityBackendException.class);

        String firstSecret = store.lastGeneratedSecret;
        assertThat(store.find(new TenantId("acme")).orElseThrow().status()).isEqualTo(TenantStatus.PROVISIONING);
        store.calls.clear();

        OnboardingResult resumed = service.onboard(new TenantId("acme"), "Acme Corp");

        assertThat(store.calls).containsExactly("configure", "markReady");
        assertThat(resumed.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(resumed.credential().clientSecret()).isNotEqualTo(firstSecret);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("Rejects null or blank displayName before touching the store")
    void rejectsBlankDisplayNameWithoutCallingStore(String displayName) {
        FakeTenantStore store = new FakeTenantStore();
        TenantOnboardingService service = new TenantOnboardingService(store, "https://auth.example.com", FIXED_CLOCK);

        assertThatThrownBy(() -> service.onboard(new TenantId("acme"), displayName))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("displayName");

        assertThat(store.calls).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "///"})
    @DisplayName("Rejects null, blank or slash-only issuer base URL")
    void rejectsBlankOrSlashOnlyBaseUrl(String baseUrl) {
        FakeTenantStore store = new FakeTenantStore();

        assertThatThrownBy(() -> new TenantOnboardingService(store, baseUrl, FIXED_CLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("issuerBaseUrl");
    }

    @Test
    @DisplayName("Strips trailing slashes from the issuer base URL so the issuer has no double slash")
    void stripsTrailingSlashesFromIssuerBaseUrl() {
        FakeTenantStore store = new FakeTenantStore();
        TenantOnboardingService service =
                new TenantOnboardingService(store, "https://auth.example.com///", FIXED_CLOCK);

        OnboardingResult result = service.onboard(new TenantId("acme"), "Acme Corp");

        assertThat(result.issuer()).isEqualTo("https://auth.example.com/realms/acme");
    }

    private static final class FakeTenantStore implements TenantStore {

        private final Map<TenantId, Tenant> tenants = new HashMap<>();
        private final List<String> calls = new ArrayList<>();
        private int secretCounter;
        private String lastGeneratedSecret;
        private boolean failNextConfigure;
        private boolean failNextMarkReady;

        void putReady(TenantId id, String displayName, TenantStatus status, Instant createdAt) {
            tenants.put(id, new Tenant(id, displayName, status, createdAt));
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
            calls.add("createProvisioning");
            tenants.put(id, new Tenant(id, displayName, TenantStatus.PROVISIONING, createdAt));
        }

        @Override
        public ManagementCredential configure(TenantId id) {
            calls.add("configure");
            lastGeneratedSecret = "secret-" + (++secretCounter);
            if (failNextConfigure) {
                failNextConfigure = false;
                throw new SimulatedBackendException("Simulated configure failure");
            }
            return new ManagementCredential("tenant-management", lastGeneratedSecret);
        }

        @Override
        public void markReady(TenantId id) {
            calls.add("markReady");
            if (failNextMarkReady) {
                failNextMarkReady = false;
                throw new SimulatedBackendException("Simulated markReady failure");
            }
            Tenant current = tenants.get(id);
            tenants.put(id, new Tenant(current.id(), current.displayName(), TenantStatus.ACTIVE, current.createdAt()));
        }

        @Override
        public void setEnabled(TenantId id, boolean enabled) {
            tenants.computeIfPresent(
                    id,
                    (k, current) -> new Tenant(
                            current.id(),
                            current.displayName(),
                            enabled ? TenantStatus.ACTIVE : TenantStatus.SUSPENDED,
                            current.createdAt()));
        }

        @Override
        public ManagementCredential rotateManagementSecret(TenantId id) {
            throw new UnsupportedOperationException();
        }

        private static final class SimulatedBackendException extends IdentityBackendException {
            SimulatedBackendException(String message) {
                super(message);
            }
        }
    }
}
