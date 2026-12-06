package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.role.InvalidRoleException;
import io.tech.siose.identityprovider.role.RoleAlreadyExistsException;
import io.tech.siose.identityprovider.role.RoleName;
import io.tech.siose.identityprovider.role.RoleNotFoundException;
import io.tech.siose.identityprovider.role.TenantRole;
import io.tech.siose.identityprovider.role.TenantRoleStore;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.user.UserId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link TenantRoleStore} backed by Keycloak realm roles (ADR-0008). Only realm roles carrying
 * {@code identity-provider.managed=true} exist for the tenant: Keycloak's built-in roles and any
 * role created by hand are invisible, and client roles (such as {@code realm-management}'s admin
 * roles) are never touched, because this store only uses realm-role endpoints (I7).
 */
class KeycloakTenantRoleStore implements TenantRoleStore {

    static final String ATTR_MANAGED = KeycloakTenantClientStore.ATTR_MANAGED;
    private static final String MANAGED = "true";

    private static final Logger log = LoggerFactory.getLogger(KeycloakTenantRoleStore.class);

    private final KeycloakAdminApi adminApi;

    KeycloakTenantRoleStore(KeycloakAdminApi adminApi) {
        this.adminApi = Objects.requireNonNull(adminApi, "adminApi must not be null");
    }

    @Override
    public Optional<TenantRole> find(TenantId tenantId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        return findManaged(tenantId, name).map(role -> toTenantRole(name, role));
    }

    @Override
    public List<TenantRole> list(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return adminApi.listRealmRoles(tenantId.value()).stream()
                .filter(KeycloakTenantRoleStore::isManaged)
                .flatMap(role -> toTenantRoleOrSkip(tenantId, role).stream())
                .toList();
    }

    @Override
    public TenantRole create(TenantId tenantId, RoleName name, String description) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        try {
            RoleRepresentation created = adminApi.createRealmRole(
                    tenantId.value(), name.value(), description, Map.of(ATTR_MANAGED, List.of(MANAGED)));
            return toTenantRole(name, created);
        } catch (KeycloakConflictException ex) {
            throw new RoleAlreadyExistsException(name.value());
        }
    }

    @Override
    public void delete(TenantId tenantId, RoleName name) {
        RoleRepresentation role = requireManaged(tenantId, name);
        adminApi.deleteRealmRole(tenantId.value(), role.name());
    }

    @Override
    public List<TenantRole> userRoles(TenantId tenantId, UserId userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        // Role mappings come back without attributes, so filter them against the managed roles.
        Set<String> assigned = adminApi.userRealmRoles(tenantId.value(), userId.value()).stream()
                .map(RoleRepresentation::name)
                .collect(Collectors.toSet());
        return list(tenantId).stream()
                .filter(role -> assigned.contains(role.name().value()))
                .toList();
    }

    @Override
    public void assign(TenantId tenantId, UserId userId, RoleName name) {
        Objects.requireNonNull(userId, "userId must not be null");
        RoleRepresentation role = requireManaged(tenantId, name);
        adminApi.addUserRealmRole(tenantId.value(), userId.value(), role);
    }

    @Override
    public void unassign(TenantId tenantId, UserId userId, RoleName name) {
        Objects.requireNonNull(userId, "userId must not be null");
        RoleRepresentation role = requireManaged(tenantId, name);
        adminApi.removeUserRealmRole(tenantId.value(), userId.value(), role);
    }

    private Optional<RoleRepresentation> findManaged(TenantId tenantId, RoleName name) {
        return adminApi.findRealmRole(tenantId.value(), name.value()).filter(KeycloakTenantRoleStore::isManaged);
    }

    private RoleRepresentation requireManaged(TenantId tenantId, RoleName name) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        return findManaged(tenantId, name).orElseThrow(() -> new RoleNotFoundException(name.value()));
    }

    private static boolean isManaged(RoleRepresentation role) {
        return role.hasAttribute(ATTR_MANAGED, MANAGED);
    }

    private Optional<TenantRole> toTenantRoleOrSkip(TenantId tenantId, RoleRepresentation role) {
        try {
            return Optional.of(toTenantRole(new RoleName(role.name()), role));
        } catch (InvalidRoleException ex) {
            log.warn(
                    "Skipping malformed managed role '{}' in tenant '{}': {}",
                    role.name(),
                    tenantId.value(),
                    ex.getMessage());
            return Optional.empty();
        }
    }

    private static TenantRole toTenantRole(RoleName name, RoleRepresentation role) {
        return new TenantRole(name, role.description());
    }
}
