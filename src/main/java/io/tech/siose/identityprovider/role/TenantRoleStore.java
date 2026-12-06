package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.user.UserId;
import java.util.List;
import java.util.Optional;

/**
 * Storage port for tenant roles. Implementations only ever expose roles the facade created
 * (ADR-0008, I7); every other role in the tenant's realm behaves as if it did not exist.
 */
public interface TenantRoleStore {

    Optional<TenantRole> find(TenantId tenantId, RoleName name);

    List<TenantRole> list(TenantId tenantId);

    TenantRole create(TenantId tenantId, RoleName name, String description);

    void delete(TenantId tenantId, RoleName name);

    /** The tenant roles assigned to the user; built-in roles are left out. */
    List<TenantRole> userRoles(TenantId tenantId, UserId userId);

    void assign(TenantId tenantId, UserId userId, RoleName name);

    void unassign(TenantId tenantId, UserId userId, RoleName name);
}
