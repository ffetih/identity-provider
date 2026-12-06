package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import io.tech.siose.identityprovider.user.InvalidUserException;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserService;
import io.tech.siose.identityprovider.user.UserAlreadyExistsException;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import io.tech.siose.identityprovider.user.Username;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integration tests of {@link KeycloakTenantUserStore} and {@link TenantUserService} against real
 * Keycloak 26.8.2, proving user CRUD, search, that service-account users are invisible to every
 * operation (I7), cross-tenant isolation of user IDs and usernames, update semantics for omitted
 * fields (ADR-0007), duplicate 409 handling, and temporary password enforcement
 * ({@code UPDATE_PASSWORD} on both create and reset, plan §4.4).
 */
@Testcontainers
@DisplayName("KeycloakTenantUserStore CRUD and temporary password enforcement against real Keycloak (plan §4.4)")
class KeycloakTenantUserStoreIT {

    private static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    private static final String SERVICE_ACCOUNT_SECRET = "user-store-it-service-account-secret";
    private static final TenantId TENANT = new TenantId("acme");
    private static final TenantId OTHER_TENANT = new TenantId("globex");

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static KeycloakAdminApi adminApi;
    private static TenantUserService userService;

    @BeforeAll
    static void seedTenant() {
        String baseUrl = KeycloakContainers.baseUrl(keycloak);
        RestClient restClient = RestClient.create(baseUrl);
        KeycloakAdminApi bootstrapAdmin = new KeycloakAdminApi(
                restClient,
                new MasterTokenClient(restClient)
                        .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
                        .accessToken());

        bootstrapAdmin.ensureServiceAccountClient("master", SERVICE_ACCOUNT_CLIENT_ID, SERVICE_ACCOUNT_SECRET);
        bootstrapAdmin.ensureServiceAccountRealmRole("master", SERVICE_ACCOUNT_CLIENT_ID, "create-realm");
        bootstrapAdmin.ensureDefaultClientScope("master", SERVICE_ACCOUNT_CLIENT_ID, "kc-admin-api");

        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        KeycloakAdminApi serviceAccountAdmin = new KeycloakAdminApi(
                restClient,
                () -> tokenClient
                        .clientCredentialsToken(SERVICE_ACCOUNT_CLIENT_ID, SERVICE_ACCOUNT_SECRET)
                        .accessToken());

        KeycloakTenantStore tenantStore = new KeycloakTenantStore(serviceAccountAdmin);
        TenantOnboardingService onboarding = new TenantOnboardingService(tenantStore, baseUrl);
        onboarding.onboard(TENANT, "Acme Corp");
        onboarding.onboard(OTHER_TENANT, "Globex Inc");

        adminApi = serviceAccountAdmin;
        userService = new TenantUserService(new KeycloakTenantUserStore(serviceAccountAdmin));
    }

    @Test
    @DisplayName("Creates, searches, updates, resets temporary password (UPDATE_PASSWORD), and deletes a user")
    void fullUserLifecycleAndTemporaryPasswordEnforcement() {
        TenantUser created =
                userService.create(TENANT, new Username("alice"), "alice@acme.com", "Alice", "Smith", "TempPass1!");

        assertThat(created.id().value()).isNotBlank();
        assertThat(created.username().value()).isEqualTo("alice");
        assertThat(created.email()).isEqualTo("alice@acme.com");
        assertThat(created.firstName()).isEqualTo("Alice");
        assertThat(created.lastName()).isEqualTo("Smith");
        assertThat(created.enabled()).isTrue();
        assertThat(created.passwordChangeRequired()).isTrue();

        userService.create(TENANT, new Username("bob"), "bob@acme.com", "Bob", "Jones", "TempPass1!");

        // List excludes service-account users (e.g. service-account-tenant-management) and sorts by username.
        // Other tests share the realm and JUnit's method order is not fixed, so check order, not the exact set.
        List<TenantUser> all = userService.list(TENANT, null);
        assertThat(all)
                .extracting(u -> u.username().value())
                .contains("alice", "bob")
                .isSorted()
                .doesNotContain("service-account-tenant-management");

        // Search filters results
        assertThat(userService.list(TENANT, "ali"))
                .extracting(u -> u.username().value())
                .containsExactly("alice");

        // Update profile and disable
        TenantUser updated = userService.update(TENANT, created.id(), "alice2@acme.com", "Alicia", "Smith", false);
        assertThat(updated.email()).isEqualTo("alice2@acme.com");
        assertThat(updated.firstName()).isEqualTo("Alicia");
        assertThat(updated.enabled()).isFalse();
        // The update PUT carries no requiredActions, so Keycloak keeps UPDATE_PASSWORD
        assertThat(updated.passwordChangeRequired()).isTrue();

        // Resetting password marks UPDATE_PASSWORD required (plan §4.4)
        userService.setTemporaryPassword(TENANT, created.id(), "NewTempPass2!");
        TenantUser afterReset = userService.get(TENANT, created.id());
        assertThat(afterReset.passwordChangeRequired()).isTrue();

        // Delete removes user
        userService.delete(TENANT, created.id());
        assertThatThrownBy(() -> userService.get(TENANT, created.id())).isInstanceOf(UserNotFoundException.class);
    }

    @Test
    @DisplayName("Duplicate username or email maps Keycloak 409 to UserAlreadyExistsException")
    void duplicateUserMaps409ToUserAlreadyExists() {
        userService.create(TENANT, new Username("carol"), "carol@acme.com", "Carol", "Lee", "TempPass1!");

        assertThatThrownBy(() -> userService.create(
                        TENANT, new Username("carol"), "other@acme.com", "Carol", "Lee", "TempPass2!"))
                .isInstanceOf(UserAlreadyExistsException.class);

        // Realms keep Keycloak's default duplicateEmailsAllowed=false, so a reused email is a 409 too
        assertThatThrownBy(() ->
                        userService.create(TENANT, new Username("dave"), "carol@acme.com", "Dave", "Lee", "TempPass3!"))
                .isInstanceOf(UserAlreadyExistsException.class);
    }

    @Test
    @DisplayName("Service-account users are invisible to get, update, password reset, delete and search (I7)")
    void serviceAccountUsersAreInvisibleToEveryOperation() {
        // The tenant knows this ID: it is the sub claim of its own tenant-management token
        UserRepresentation serviceAccount = adminApi.findUserByUsername(
                        TENANT.value(), "service-account-tenant-management")
                .orElseThrow();
        assertThat(serviceAccount.isServiceAccount()).isTrue();
        UserId serviceAccountId = new UserId(serviceAccount.id());

        assertThatThrownBy(() -> userService.get(TENANT, serviceAccountId)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.update(TENANT, serviceAccountId, null, null, null, false))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.setTemporaryPassword(TENANT, serviceAccountId, "TempPass1!"))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.delete(TENANT, serviceAccountId))
                .isInstanceOf(UserNotFoundException.class);
        assertThat(userService.list(TENANT, "service")).isEmpty();

        // Nothing above reached Keycloak: the service account is still there and still enabled
        UserRepresentation after =
                adminApi.findUserById(TENANT.value(), serviceAccount.id()).orElseThrow();
        assertThat(after.enabled()).isTrue();
    }

    @Test
    @DisplayName("Getting or updating a missing user throws UserNotFoundException")
    void missingUserThrowsUserNotFound() {
        UserId missing = new UserId("00000000-0000-0000-0000-000000000000");
        assertThatThrownBy(() -> userService.get(TENANT, missing)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.update(TENANT, missing, null, null, null, true))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    @DisplayName("An update with null profile fields keeps their current values (ADR-0007)")
    void updateWithNullProfileFieldsKeepsCurrentValues() {
        TenantUser henry =
                userService.create(TENANT, new Username("henry"), "henry@acme.com", "Henry", "Ford", "TempPass1!");

        TenantUser updated = userService.update(TENANT, henry.id(), null, null, null, false);

        assertThat(updated.email()).isEqualTo("henry@acme.com");
        assertThat(updated.firstName()).isEqualTo("Henry");
        assertThat(updated.lastName()).isEqualTo("Ford");
        assertThat(updated.enabled()).isFalse();
    }

    @Test
    @DisplayName("A user ID from another tenant is not found there, and usernames and emails are per tenant (I5)")
    void userIdsAndUsernamesAreIsolatedPerTenant() {
        TenantUser grace =
                userService.create(TENANT, new Username("grace"), "grace@acme.com", "Grace", "Hopper", "TempPass1!");

        assertThatThrownBy(() -> userService.get(OTHER_TENANT, grace.id())).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.update(OTHER_TENANT, grace.id(), null, null, null, false))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.setTemporaryPassword(OTHER_TENANT, grace.id(), "TempPass2!"))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.delete(OTHER_TENANT, grace.id()))
                .isInstanceOf(UserNotFoundException.class);
        assertThat(userService.list(OTHER_TENANT, "grace")).isEmpty();

        // Untouched in its own tenant
        assertThat(userService.get(TENANT, grace.id()).enabled()).isTrue();

        // The same username and email are free in another tenant, with a different ID
        TenantUser otherGrace = userService.create(
                OTHER_TENANT, new Username("grace"), "grace@acme.com", "Grace", "Hopper", "TempPass1!");
        assertThat(otherGrace.id()).isNotEqualTo(grace.id());
    }

    @Test
    @DisplayName(
            "Keycloak's user-profile rules reject a name with '<' as a 400 on that field, on create and update (ADR-0009)")
    void userProfileViolationsBecomeFieldValidationErrors() {
        assertThatThrownBy(() ->
                        userService.create(TENANT, new Username("mallory"), null, "Mal<script>", null, "TempPass1!"))
                .isInstanceOfSatisfying(
                        InvalidUserException.class, ex -> assertThat(ex.field()).isEqualTo("firstName"));

        TenantUser nina = userService.create(TENANT, new Username("nina"), null, "Nina", "Simone", "TempPass1!");
        assertThatThrownBy(() -> userService.update(TENANT, nina.id(), null, null, "<b>Simone</b>", true))
                .isInstanceOfSatisfying(
                        InvalidUserException.class, ex -> assertThat(ex.field()).isEqualTo("lastName"));
        assertThat(userService.get(TENANT, nina.id()).lastName()).isEqualTo("Simone");
    }

    @Test
    @DisplayName("Changing an email to one another user has maps Keycloak 409 to UserAlreadyExistsException (ADR-0009)")
    void updateToDuplicateEmailIsAConflict() {
        userService.create(TENANT, new Username("olga"), "olga@acme.com", null, null, "TempPass1!");
        TenantUser oscar =
                userService.create(TENANT, new Username("oscar"), "oscar@acme.com", null, null, "TempPass1!");

        assertThatThrownBy(() -> userService.update(TENANT, oscar.id(), "olga@acme.com", null, null, true))
                .isInstanceOf(UserAlreadyExistsException.class);
        assertThat(userService.get(TENANT, oscar.id()).email()).isEqualTo("oscar@acme.com");
    }
}
