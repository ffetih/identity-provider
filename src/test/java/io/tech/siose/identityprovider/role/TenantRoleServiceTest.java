package io.tech.siose.identityprovider.role;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserStore;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import io.tech.siose.identityprovider.user.Username;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests of {@link RoleName} and {@link TenantRoleService}: name rules and reserved built-ins,
 * sorting, description rules, and the user and role checks that guard every assignment (ADR-0008).
 */
@DisplayName("TenantRoleService and RoleName rules (ADR-0008)")
class TenantRoleServiceTest {

    private static final TenantId ACME = new TenantId("acme");
    private static final UserId ALICE = new UserId("alice-id");
    private static final UserId UNKNOWN_USER = new UserId("unknown-id");

    private final FakeRoleStore roleStore = new FakeRoleStore();
    private final TenantRoleService service = new TenantRoleService(roleStore, new SingleUserStore(ALICE));

    @ParameterizedTest
    @ValueSource(strings = {"admin", "orders:read", "billing.admin", "support_l2", "a1", "team-lead"})
    @DisplayName("Accepts valid role names")
    void acceptsValidRoleNames(String name) {
        assertThat(new RoleName(name).value()).isEqualTo(name);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "a", "Admin", "1admin", "admin-", "orders read", "orders/read"})
    @DisplayName("Rejects malformed role names with InvalidRoleException")
    void rejectsMalformedRoleNames(String name) {
        assertThatThrownBy(() -> new RoleName(name)).isInstanceOf(InvalidRoleException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"offline_access", "uma_authorization", "default-roles-acme"})
    @DisplayName("Rejects Keycloak's built-in role names as reserved (I7)")
    void rejectsReservedBuiltInRoleNames(String name) {
        assertThatThrownBy(() -> new RoleName(name))
                .isInstanceOf(InvalidRoleException.class)
                .hasMessageContaining("reserved");
    }

    @Test
    @DisplayName("Lists roles sorted by name and normalizes descriptions")
    void listsSortedAndNormalizesDescriptions() {
        service.create(ACME, new RoleName("support"), "  Support desk  ");
        service.create(ACME, new RoleName("admin"), "   ");

        assertThat(service.list(ACME)).extracting(role -> role.name().value()).containsExactly("admin", "support");
        assertThat(service.get(ACME, new RoleName("support")).description()).isEqualTo("Support desk");
        assertThat(service.get(ACME, new RoleName("admin")).description()).isNull();
    }

    @Test
    @DisplayName("Rejects a description longer than 255 characters before calling the store")
    void rejectsTooLongDescription() {
        assertThatThrownBy(() -> service.create(ACME, new RoleName("admin"), "x".repeat(256)))
                .isInstanceOf(InvalidRoleException.class)
                .hasMessageContaining("description");
        assertThat(roleStore.roles).isEmpty();
    }

    @Test
    @DisplayName("Get and delete of a missing role throw RoleNotFoundException")
    void missingRoleIsNotFound() {
        RoleName missing = new RoleName("missing");
        assertThatThrownBy(() -> service.get(ACME, missing)).isInstanceOf(RoleNotFoundException.class);
        assertThatThrownBy(() -> service.delete(ACME, missing)).isInstanceOf(RoleNotFoundException.class);
    }

    @Test
    @DisplayName("Assign, unassign and user roles check the user first; an unknown user never reaches the role store")
    void unknownUserIsNotFoundBeforeAnyRoleCall() {
        RoleName admin = new RoleName("admin");
        service.create(ACME, admin, null);

        assertThatThrownBy(() -> service.assign(ACME, UNKNOWN_USER, admin)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> service.unassign(ACME, UNKNOWN_USER, admin)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> service.userRoles(ACME, UNKNOWN_USER)).isInstanceOf(UserNotFoundException.class);
        assertThat(roleStore.calls).isEmpty();
    }

    @Test
    @DisplayName("Assigning a missing role throws RoleNotFoundException without calling assign")
    void assigningMissingRoleIsNotFound() {
        assertThatThrownBy(() -> service.assign(ACME, ALICE, new RoleName("missing")))
                .isInstanceOf(RoleNotFoundException.class);
        assertThat(roleStore.calls).isEmpty();
    }

    @Test
    @DisplayName("Assigns, lists sorted user roles, and only unassigns a role the user has (idempotent)")
    void assignsAndUnassignsIdempotently() {
        RoleName support = new RoleName("support");
        RoleName admin = new RoleName("admin");
        service.create(ACME, support, null);
        service.create(ACME, admin, null);

        service.assign(ACME, ALICE, support);
        service.assign(ACME, ALICE, admin);
        assertThat(service.userRoles(ACME, ALICE))
                .extracting(role -> role.name().value())
                .containsExactly("admin", "support");

        service.unassign(ACME, ALICE, admin);
        service.unassign(ACME, ALICE, admin);
        assertThat(service.userRoles(ACME, ALICE))
                .extracting(role -> role.name().value())
                .containsExactly("support");
        assertThat(roleStore.calls).containsExactly("assign support", "assign admin", "unassign admin");
    }

    /** Knows exactly one user; every other ID is not found, like a service account or another tenant's user. */
    private record SingleUserStore(UserId known) implements TenantUserStore {

        @Override
        public Optional<TenantUser> find(TenantId tenantId, UserId userId) {
            return known.equals(userId)
                    ? Optional.of(new TenantUser(known, new Username("alice"), null, null, null, true, false))
                    : Optional.empty();
        }

        @Override
        public List<TenantUser> list(TenantId tenantId, String search) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TenantUser create(
                TenantId tenantId,
                Username username,
                String email,
                String firstName,
                String lastName,
                String temporaryPassword) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TenantUser update(
                TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(TenantId tenantId, UserId userId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeRoleStore implements TenantRoleStore {

        private final Map<RoleName, TenantRole> roles = new LinkedHashMap<>();
        private final Set<RoleName> assigned = new HashSet<>();
        private final List<String> calls = new ArrayList<>();

        @Override
        public Optional<TenantRole> find(TenantId tenantId, RoleName name) {
            return Optional.ofNullable(roles.get(name));
        }

        @Override
        public List<TenantRole> list(TenantId tenantId) {
            return List.copyOf(roles.values());
        }

        @Override
        public TenantRole create(TenantId tenantId, RoleName name, String description) {
            TenantRole role = new TenantRole(name, description);
            roles.put(name, role);
            return role;
        }

        @Override
        public void delete(TenantId tenantId, RoleName name) {
            roles.remove(name);
            assigned.remove(name);
        }

        @Override
        public List<TenantRole> userRoles(TenantId tenantId, UserId userId) {
            return roles.values().stream()
                    .filter(role -> assigned.contains(role.name()))
                    .toList();
        }

        @Override
        public void assign(TenantId tenantId, UserId userId, RoleName name) {
            calls.add("assign " + name.value());
            assigned.add(name);
        }

        @Override
        public void unassign(TenantId tenantId, UserId userId, RoleName name) {
            calls.add("unassign " + name.value());
            assigned.remove(name);
        }
    }
}
