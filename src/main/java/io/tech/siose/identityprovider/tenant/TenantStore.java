package io.tech.siose.identityprovider.tenant;

import java.time.Instant;
import java.util.Optional;

public interface TenantStore {

    Optional<Tenant> find(TenantId id);

    void createProvisioning(TenantId id, String displayName, Instant createdAt);

    ManagementCredential configure(TenantId id);

    void markReady(TenantId id);
}
