package io.tech.siose.identityprovider.tenant;

import java.util.Objects;

/**
 * Suspends and reactivates {@code READY} tenants by toggling only the backend's enabled state.
 * Tenants in {@code PROVISIONING} are rejected with {@link TenantNotReadyException} so only
 * onboarding can open the activation gate (ADR-0005).
 */
public class TenantLifecycleService {

    private final TenantStore store;
    private final IssuerUrl issuerUrl;

    public TenantLifecycleService(TenantStore store, String issuerBaseUrl) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.issuerUrl = IssuerUrl.of(issuerBaseUrl);
    }

    public TenantSummary suspend(TenantId id) {
        return changeEnabled(id, false);
    }

    public TenantSummary activate(TenantId id) {
        return changeEnabled(id, true);
    }

    public ManagementCredential rotateCredentials(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        Tenant current = store.find(id).orElseThrow(() -> new TenantNotFoundException(id.value()));
        if (current.status() == TenantStatus.PROVISIONING) {
            throw new TenantNotReadyException(id.value());
        }
        return store.rotateManagementSecret(id);
    }

    private TenantSummary changeEnabled(TenantId id, boolean enabled) {
        Objects.requireNonNull(id, "id must not be null");
        Tenant current = store.find(id).orElseThrow(() -> new TenantNotFoundException(id.value()));
        if (current.status() == TenantStatus.PROVISIONING) {
            throw new TenantNotReadyException(id.value());
        }

        TenantStatus target = enabled ? TenantStatus.ACTIVE : TenantStatus.SUSPENDED;
        if (current.status() != target) {
            store.setEnabled(id, enabled);
            current = store.find(id)
                    .orElseThrow(() -> new IllegalStateException("Tenant '" + id + "' not found after status update"));
        }
        return new TenantSummary(current, issuerUrl.forTenant(current.id()));
    }
}
