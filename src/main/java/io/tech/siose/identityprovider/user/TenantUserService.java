package io.tech.siose.identityprovider.user;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Domain service for tenant-scoped user management. Enforces plan §4.4: every password set
 * through the Tenant API is temporary so the user must change it at first sign-in.
 */
public class TenantUserService {

    private final TenantUserStore store;

    public TenantUserService(TenantUserStore store) {
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    public List<TenantUser> list(TenantId tenantId, String search) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        String normalizedSearch = (search == null || search.isBlank()) ? null : search.trim();
        return store.list(tenantId, normalizedSearch).stream()
                .sorted(Comparator.comparing(user -> user.username().value()))
                .toList();
    }

    public TenantUser get(TenantId tenantId, UserId userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        return store.find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
    }

    public TenantUser create(
            TenantId tenantId,
            Username username,
            String email,
            String firstName,
            String lastName,
            String temporaryPassword) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(username, "username must not be null");
        requireNonBlank(temporaryPassword, "temporaryPassword");
        return store.create(
                tenantId,
                username,
                normalizeOptional(email),
                normalizeOptional(firstName),
                normalizeOptional(lastName),
                temporaryPassword);
    }

    public TenantUser update(
            TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        return store.update(
                tenantId,
                userId,
                normalizeOptional(email),
                normalizeOptional(firstName),
                normalizeOptional(lastName),
                enabled);
    }

    public void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        requireNonBlank(temporaryPassword, "temporaryPassword");
        store.find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
        store.setTemporaryPassword(tenantId, userId, temporaryPassword);
    }

    public void delete(TenantId tenantId, UserId userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        store.find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
        store.delete(tenantId, userId);
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidUserException(field, field + " must not be blank");
        }
    }

    private static String normalizeOptional(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
