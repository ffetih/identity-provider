package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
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
 * Keycloak 26.8.2, proving user CRUD, search, service-account exclusion, duplicate 409 handling,
 * and temporary password enforcement ({@code UPDATE_PASSWORD} on both create and reset, plan §4.4).
 */
@Testcontainers
@DisplayName("KeycloakTenantUserStore CRUD and temporary password enforcement against real Keycloak (plan §4.4)")
class KeycloakTenantUserStoreIT {

    private static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    private static final String SERVICE_ACCOUNT_SECRET = "user-store-it-service-account-secret";
    private static final TenantId TENANT = new TenantId("acme");

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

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
        new TenantOnboardingService(tenantStore, baseUrl).onboard(TENANT, "Acme Corp");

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

        // List excludes service-account users (e.g. service-account-tenant-management) and sorts by username
        List<TenantUser> all = userService.list(TENANT, null);
        assertThat(all)
                .extracting(u -> u.username().value())
                .containsExactly("alice", "bob")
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
    }

    @Test
    @DisplayName("Getting or updating a missing user throws UserNotFoundException")
    void missingUserThrowsUserNotFound() {
        UserId missing = new UserId("00000000-0000-0000-0000-000000000000");
        assertThatThrownBy(() -> userService.get(TENANT, missing)).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> userService.update(TENANT, missing, null, null, null, true))
                .isInstanceOf(UserNotFoundException.class);
    }
}
