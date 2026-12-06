package io.tech.siose.identityprovider.user;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.List;
import java.util.Optional;

public interface TenantUserStore {

    Optional<TenantUser> find(TenantId tenantId, UserId userId);

    List<TenantUser> list(TenantId tenantId, String search);

    TenantUser create(
            TenantId tenantId,
            Username username,
            String email,
            String firstName,
            String lastName,
            String temporaryPassword);

    TenantUser update(
            TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled);

    void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword);

    void delete(TenantId tenantId, UserId userId);
}
