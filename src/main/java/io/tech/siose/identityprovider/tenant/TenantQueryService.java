package io.tech.siose.identityprovider.tenant;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public class TenantQueryService {

    private final TenantStore store;
    private final IssuerUrl issuerUrl;

    public TenantQueryService(TenantStore store, String issuerBaseUrl) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.issuerUrl = IssuerUrl.of(issuerBaseUrl);
    }

    public TenantSummary get(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        Tenant tenant = store.find(id).orElseThrow(() -> new TenantNotFoundException(id.value()));
        return new TenantSummary(tenant, issuerUrl.forTenant(tenant.id()));
    }

    public List<TenantSummary> list() {
        return store.findAll().stream()
                .sorted(Comparator.comparing(tenant -> tenant.id().value()))
                .map(tenant -> new TenantSummary(tenant, issuerUrl.forTenant(tenant.id())))
                .toList();
    }

    public String issuerFor(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        return issuerUrl.forTenant(id);
    }
}
