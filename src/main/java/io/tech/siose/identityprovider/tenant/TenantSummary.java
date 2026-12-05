package io.tech.siose.identityprovider.tenant;

import java.util.Objects;

public record TenantSummary(Tenant tenant, String issuer) {

    public TenantSummary {
        Objects.requireNonNull(tenant, "tenant must not be null");
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("issuer must not be blank");
        }
    }
}
