package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.user.TenantUserStore;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Domain service for tenant roles (plan §5.2, ADR-0008). Roles are only ever assigned to tenant
 * users: the user is looked up through {@link TenantUserStore} first, which hides service-account
 * users and other tenants' users (I7, I5). Assign and unassign are idempotent.
 */
public class TenantRoleService {

    static final int DESCRIPTION_MAX_LENGTH = 255;

    private final TenantRoleStore roles;
    private final TenantUserStore users;

    public TenantRoleService(TenantRoleStore roles, TenantUserStore users) {
        this.roles = Objects.requireNonNull(roles, "roles must not be null");
        this.users = Objects.requireNonNull(users, "users must not be null");
    }

    public List<TenantRole> list(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return sorted(roles.list(tenantId));
    }

    public TenantRole get(TenantId tenantId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        return requireRole(tenantId, name);
    }

    public TenantRole create(TenantId tenantId, RoleName name, String description) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        String normalized = (description == null || description.isBlank()) ? null : description.trim();
        if (normalized != null && normalized.length() > DESCRIPTION_MAX_LENGTH) {
            throw new InvalidRoleException(
                    "description", "description must be at most " + DESCRIPTION_MAX_LENGTH + " characters");
        }
        return roles.create(tenantId, name, normalized);
    }

    public void delete(TenantId tenantId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        requireRole(tenantId, name);
        roles.delete(tenantId, name);
    }

    public List<TenantRole> userRoles(TenantId tenantId, UserId userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        requireUser(tenantId, userId);
        return sorted(roles.userRoles(tenantId, userId));
    }

    public void assign(TenantId tenantId, UserId userId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        requireUser(tenantId, userId);
        requireRole(tenantId, name);
        roles.assign(tenantId, userId, name);
    }

    public void unassign(TenantId tenantId, UserId userId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        requireUser(tenantId, userId);
        requireRole(tenantId, name);
        boolean assigned = roles.userRoles(tenantId, userId).stream()
                .anyMatch(role -> role.name().equals(name));
        if (assigned) {
            roles.unassign(tenantId, userId, name);
        }
    }

    private void requireUser(TenantId tenantId, UserId userId) {
        users.find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
    }

    private TenantRole requireRole(TenantId tenantId, RoleName name) {
        return roles.find(tenantId, name).orElseThrow(() -> new RoleNotFoundException(name.value()));
    }

    private static List<TenantRole> sorted(List<TenantRole> list) {
        return list.stream()
                .sorted(Comparator.comparing(role -> role.name().value()))
                .toList();
    }
}
