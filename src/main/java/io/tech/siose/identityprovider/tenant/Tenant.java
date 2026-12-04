package io.tech.siose.identityprovider.tenant;

import java.time.Instant;
import java.util.Objects;

public record Tenant(TenantId id, String displayName, TenantStatus status, Instant createdAt) {

    public Tenant {
        Objects.requireNonNull(id, "id must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
