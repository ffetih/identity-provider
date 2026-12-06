package io.tech.siose.identityprovider.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests of {@link Username}, {@link UserId}, and {@link TenantUserService} covering CRUD,
 * sorting, temporary password enforcement (plan §4.4), and domain validation guards.
 */
@DisplayName("TenantUserService CRUD, temporary password rules, and value objects (plan §4.4)")
class TenantUserServiceTest {

    private static final TenantId ACME = new TenantId("acme");

    @ParameterizedTest
    @ValueSource(strings = {"alice", "bob.smith", "user_1", "alice@acme.com", "a1b"})
    @DisplayName("Accepts valid lowercase usernames")
    void acceptsValidUsernames(String username) {
        assertThat(new Username(username).value()).isEqualTo(username);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {"", "  ", "ab", "Alice", "-alice", "alice-", "alice smith", "alice/1", "service-account-foo"})
    @DisplayName("Rejects invalid usernames with InvalidUserException")
    void rejectsInvalidUsernames(String badUsername) {
        assertThatThrownBy(() -> new Username(badUsername)).isInstanceOf(InvalidUserException.class);
    }

    @Test
    @DisplayName("Creates, lists (sorted), updates, resets temporary password, and deletes users")
    void fullUserCrudAndSorting() {
        FakeUserStore store = new FakeUserStore();
        TenantUserService service = new TenantUserService(store);

        TenantUser zeta = service.create(ACME, new Username("zeta"), "zeta@acme.com", "Zeta", "User", "TempPass1!");
        TenantUser alpha =
                service.create(ACME, new Username("alpha"), " alpha@acme.com ", "Alpha", "User", "TempPass1!");

        assertThat(zeta.passwordChangeRequired()).isTrue();
        assertThat(alpha.email()).isEqualTo("alpha@acme.com");

        assertThat(service.list(ACME, null))
                .extracting(u -> u.username().value())
                .containsExactly("alpha", "zeta");

        assertThat(service.list(ACME, " alp "))
                .extracting(u -> u.username().value())
                .containsExactly("alpha");

        TenantUser updated = service.update(ACME, alpha.id(), "new@acme.com", "Alpha2", "User2", false);
        assertThat(updated.email()).isEqualTo("new@acme.com");
        assertThat(updated.enabled()).isFalse();

        service.setTemporaryPassword(ACME, alpha.id(), "NewTempPass2!");
        assertThat(store.lastResetPassword).isEqualTo("NewTempPass2!");
        assertThat(service.get(ACME, alpha.id()).passwordChangeRequired()).isTrue();

        service.delete(ACME, zeta.id());
        assertThatThrownBy(() -> service.get(ACME, zeta.id())).isInstanceOf(UserNotFoundException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("Rejects blank temporary passwords on create and password reset before calling the store")
    void rejectsBlankTemporaryPassword(String badPassword) {
        FakeUserStore store = new FakeUserStore();
        TenantUserService service = new TenantUserService(store);
        TenantUser existing = service.create(ACME, new Username("alice"), null, null, null, "TempPass1!");

        assertThatThrownBy(() -> service.create(ACME, new Username("bob"), null, null, null, badPassword))
                .isInstanceOf(InvalidUserException.class);
        assertThatThrownBy(() -> service.setTemporaryPassword(ACME, existing.id(), badPassword))
                .isInstanceOf(InvalidUserException.class);
        assertThat(store.lastResetPassword).isNull();
    }

    @Test
    @DisplayName("Rejects duplicate usernames (409) and missing users (404)")
    void rejectsDuplicateAndMissingUsers() {
        FakeUserStore store = new FakeUserStore();
        TenantUserService service = new TenantUserService(store);

        service.create(ACME, new Username("alice"), null, null, null, "TempPass1!");
        assertThatThrownBy(() -> service.create(ACME, new Username("alice"), null, null, null, "TempPass2!"))
                .isInstanceOf(UserAlreadyExistsException.class);

        UserId missing = new UserId("missing-id");
        assertThatThrownBy(() -> service.get(ACME, missing)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> service.setTemporaryPassword(ACME, missing, "TempPass1!"))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> service.delete(ACME, missing)).isInstanceOf(UserNotFoundException.class);
    }

    private static final class FakeUserStore implements TenantUserStore {

        private final Map<UserId, TenantUser> users = new LinkedHashMap<>();
        private String lastResetPassword;

        @Override
        public Optional<TenantUser> find(TenantId tenantId, UserId userId) {
            return Optional.ofNullable(users.get(userId));
        }

        @Override
        public List<TenantUser> list(TenantId tenantId, String search) {
            if (search == null) {
                return List.copyOf(users.values());
            }
            return users.values().stream()
                    .filter(u -> u.username().value().contains(search))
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
            boolean duplicate =
                    users.values().stream().anyMatch(u -> u.username().equals(username));
            if (duplicate) {
                throw new UserAlreadyExistsException(username.value());
            }
            UserId id = new UserId(UUID.randomUUID().toString());
            TenantUser user = new TenantUser(id, username, email, firstName, lastName, true, true);
            users.put(id, user);
            return user;
        }

        @Override
        public TenantUser update(
                TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled) {
            TenantUser existing = users.get(userId);
            if (existing == null) {
                throw new UserNotFoundException(userId.value());
            }
            TenantUser updated = new TenantUser(
                    userId,
                    existing.username(),
                    email,
                    firstName,
                    lastName,
                    enabled,
                    existing.passwordChangeRequired());
            users.put(userId, updated);
            return updated;
        }

        @Override
        public void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword) {
            lastResetPassword = temporaryPassword;
            TenantUser existing = users.get(userId);
            users.put(
                    userId,
                    new TenantUser(
                            existing.id(),
                            existing.username(),
                            existing.email(),
                            existing.firstName(),
                            existing.lastName(),
                            existing.enabled(),
                            true));
        }

        @Override
        public void delete(TenantId tenantId, UserId userId) {
            users.remove(userId);
        }
    }
}
