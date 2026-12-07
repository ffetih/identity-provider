package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.user.InvalidUserException;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserStore;
import io.tech.siose.identityprovider.user.UserAlreadyExistsException;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import io.tech.siose.identityprovider.user.Username;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link TenantUserStore} backed by Keycloak realm users.
 *
 * <p>Service-account users (the one behind {@code tenant-management} and those behind
 * {@code SERVICE_M2M} clients) are not tenant users: {@link #find} and {@link #list} never return
 * them, so get, update, password reset and delete can't reach them either (I7). A tenant knows the
 * {@code tenant-management} service account's ID, because it is the {@code sub} of its own token.
 */
class KeycloakTenantUserStore implements TenantUserStore {

    static final String REQUIRED_ACTION_UPDATE_PASSWORD = "UPDATE_PASSWORD";
    private static final Set<String> PROFILE_FIELDS = Set.of("username", "email", "firstName", "lastName");

    private static final Logger log = LoggerFactory.getLogger(KeycloakTenantUserStore.class);

    private final KeycloakAdminApi adminApi;

    KeycloakTenantUserStore(KeycloakAdminApi adminApi) {
        this.adminApi = Objects.requireNonNull(adminApi, "adminApi must not be null");
    }

    @Override
    public Optional<TenantUser> find(TenantId tenantId, UserId userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        return adminApi.findUserById(tenantId.value(), userId.value())
                .filter(user -> !user.isServiceAccount())
                .map(KeycloakTenantUserStore::toTenantUser);
    }

    @Override
    public List<TenantUser> list(TenantId tenantId, String search) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return adminApi.listUsers(tenantId.value(), search).stream()
                .filter(user -> !user.isServiceAccount())
                .flatMap(user -> toTenantUserOrSkip(tenantId, user).stream())
                .toList();
    }

    @Override
    public TenantUser create(
            TenantId tenantId,
            Username username,
            String email,
            String firstName,
            String lastName,
            String temporaryPassword) {
        try {
            UserRepresentation created = adminApi.createUser(
                    tenantId.value(), username.value(), email, firstName, lastName, temporaryPassword);
            return toTenantUser(created);
        } catch (KeycloakConflictException ex) {
            throw new UserAlreadyExistsException(username.value());
        } catch (KeycloakBadRequestException ex) {
            throw rejected(ex, "user");
        }
    }

    @Override
    public TenantUser update(
            TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled) {
        TenantUser existing = find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
        try {
            UserRepresentation updated =
                    adminApi.updateUser(tenantId.value(), userId.value(), email, firstName, lastName, enabled);
            return toTenantUser(updated);
        } catch (KeycloakConflictException ex) {
            // The only unique field an update can change is the email (ADR-0009).
            throw new UserAlreadyExistsException(existing.username().value());
        } catch (KeycloakBadRequestException ex) {
            throw rejected(ex, "user");
        }
    }

    @Override
    public void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword) {
        try {
            adminApi.resetUserPassword(tenantId.value(), userId.value(), temporaryPassword);
        } catch (KeycloakBadRequestException ex) {
            // A realm password policy rejects the password with 400.
            throw rejected(ex, "temporaryPassword");
        }
    }

    @Override
    public void delete(TenantId tenantId, UserId userId) {
        adminApi.deleteUser(tenantId.value(), userId.value());
    }

    // Keycloak's own validation (user profile, password policy) answers 400. Expose only the field it
    // names, never its message, so no engine wording reaches the API (I11, ADR-0009).
    private static InvalidUserException rejected(KeycloakBadRequestException ex, String defaultField) {
        String field = ex.field() != null && PROFILE_FIELDS.contains(ex.field()) ? ex.field() : defaultField;
        log.debug("Keycloak rejected user data: {}", ex.getMessage());
        return new InvalidUserException(field, field + " was rejected by the identity engine's validation rules");
    }

    private Optional<TenantUser> toTenantUserOrSkip(TenantId tenantId, UserRepresentation user) {
        try {
            return Optional.of(toTenantUser(user));
        } catch (InvalidUserException ex) {
            // The user ID, not the username: usernames are often e-mail addresses (ADR-0016).
            log.warn("Skipping malformed user {} in tenant '{}': {}", user.id(), tenantId.value(), ex.getMessage());
            return Optional.empty();
        }
    }

    private static TenantUser toTenantUser(UserRepresentation user) {
        boolean passwordChangeRequired = user.requiredActions().contains(REQUIRED_ACTION_UPDATE_PASSWORD);
        return new TenantUser(
                new UserId(user.id()),
                new Username(user.username()),
                user.email(),
                user.firstName(),
                user.lastName(),
                user.enabled(),
                passwordChangeRequired);
    }
}
