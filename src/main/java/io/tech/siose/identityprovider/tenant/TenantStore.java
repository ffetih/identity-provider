package io.tech.siose.identityprovider.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TenantStore {

    Optional<Tenant> find(TenantId id);

    List<Tenant> findAll();

    void createProvisioning(TenantId id, String displayName, Instant createdAt);

    ManagementCredential configure(TenantId id);

    void markReady(TenantId id);

    void setEnabled(TenantId id, boolean enabled);

    ManagementCredential rotateManagementSecret(TenantId id);
}
