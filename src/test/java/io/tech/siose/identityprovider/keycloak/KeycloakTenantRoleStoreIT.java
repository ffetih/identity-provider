package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.tech.siose.identityprovider.role.RoleAlreadyExistsException;
import io.tech.siose.identityprovider.role.RoleName;
import io.tech.siose.identityprovider.role.RoleNotFoundException;
import io.tech.siose.identityprovider.role.TenantRole;
import io.tech.siose.identityprovider.role.TenantRoleService;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserService;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import io.tech.siose.identityprovider.user.Username;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integration tests of {@link KeycloakTenantRoleStore} and {@link TenantRoleService} against real
 * Keycloak 26.8.2: role CRUD and idempotent assignment, the managed-role allow-list that keeps
 * built-in, hand-made and {@code realm-management} roles out of reach (I7), no roles for service
 * accounts, and cross-tenant isolation (I5). See ADR-0008.
 */
@Testcontainers
@DisplayName("KeycloakTenantRoleStore CRUD, assignment, and I7 role protection against real Keycloak (ADR-0008)")
class KeycloakTenantRoleStoreIT {

    private static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    private static final String SERVICE_ACCOUNT_SECRET = "role-store-it-service-account-secret";
    private static final TenantId TENANT = new TenantId("acme");
    private static final TenantId OTHER_TENANT = new TenantId("globex");

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private static KeycloakAdminApi adminApi;
    private static TenantUserService userService;
    private static TenantRoleService roleService;

    @BeforeAll
    static void seedTenants() {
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

        TenantOnboardingService onboarding =
                new TenantOnboardingService(new KeycloakTenantStore(serviceAccountAdmin), baseUrl);
        onboarding.onboard(TENANT, "Acme Corp");
        onboarding.onboard(OTHER_TENANT, "Globex Inc");

        adminApi = serviceAccountAdmin;
        KeycloakTenantUserStore userStore = new KeycloakTenantUserStore(serviceAccountAdmin);
        userService = new TenantUserService(userStore);
        roleService = new TenantRoleService(new KeycloakTenantRoleStore(serviceAccountAdmin), userStore);
    }

    @Test
    @DisplayName("Creates, lists, gets, assigns (idempotent), unassigns (idempotent) and deletes a role")
    void fullRoleLifecycleWithIdempotentAssignment() {
        RoleName ordersRead = new RoleName("orders:read");
        TenantRole created = roleService.create(TENANT, ordersRead, "Read orders");
        roleService.create(TENANT, new RoleName("billing.admin"), null);

        assertThat(created.name()).isEqualTo(ordersRead);
        assertThat(created.description()).isEqualTo("Read orders");
        assertThat(roleService.get(TENANT, ordersRead).description()).isEqualTo("Read orders");

        // Only managed roles are listed: no default-roles-acme, offline_access or uma_authorization
        assertThat(roleService.list(TENANT))
                .extracting(role -> role.name().value())
                .contains("billing.admin", "orders:read")
                .isSorted()
                .noneMatch(name -> name.startsWith("default-roles-")
                        || name.equals("offline_access")
                        || name.equals("uma_authorization"));

        TenantUser ivy = createUser(TENANT, "ivy");
        roleService.assign(TENANT, ivy.id(), ordersRead);
        roleService.assign(TENANT, ivy.id(), ordersRead);

        // The user's built-in default-roles-acme mapping stays hidden
        assertThat(roleService.userRoles(TENANT, ivy.id()))
                .extracting(role -> role.name().value())
                .containsExactly("orders:read");

        roleService.unassign(TENANT, ivy.id(), ordersRead);
        roleService.unassign(TENANT, ivy.id(), ordersRead);
        assertThat(roleService.userRoles(TENANT, ivy.id())).isEmpty();

        roleService.delete(TENANT, ordersRead);
        assertThatThrownBy(() -> roleService.get(TENANT, ordersRead)).isInstanceOf(RoleNotFoundException.class);
    }

    @Test
    @DisplayName("A duplicate role maps Keycloak 409 to RoleAlreadyExistsException")
    void duplicateRoleMaps409ToRoleAlreadyExists() {
        RoleName auditor = new RoleName("auditor");
        roleService.create(TENANT, auditor, null);

        assertThatThrownBy(() -> roleService.create(TENANT, auditor, "again"))
                .isInstanceOf(RoleAlreadyExistsException.class);
    }

    @Test
    @DisplayName("Deleting an assigned role removes it from the user")
    void deletingAssignedRoleRemovesItFromUser() {
        RoleName temp = new RoleName("temp-access");
        roleService.create(TENANT, temp, null);
        TenantUser jack = createUser(TENANT, "jack");
        roleService.assign(TENANT, jack.id(), temp);

        roleService.delete(TENANT, temp);

        assertThat(roleService.userRoles(TENANT, jack.id())).isEmpty();
        assertThat(adminApi.userRealmRoles(TENANT.value(), jack.id().value()))
                .extracting(RoleRepresentation::name)
                .doesNotContain("temp-access");
    }

    @Test
    @DisplayName(
            "Roles the facade did not create (hand-made, realm-management) can't be read, assigned or deleted (I7)")
    void unmanagedRolesAreOutOfReach() {
        // A realm role created directly in Keycloak, without the managed marker
        adminApi.ensureRealmRole(TENANT.value(), "hand-made");
        RoleName handMade = new RoleName("hand-made");
        TenantUser kate = createUser(TENANT, "kate");

        assertThatThrownBy(() -> roleService.get(TENANT, handMade)).isInstanceOf(RoleNotFoundException.class);
        assertThatThrownBy(() -> roleService.assign(TENANT, kate.id(), handMade))
                .isInstanceOf(RoleNotFoundException.class);
        assertThatThrownBy(() -> roleService.delete(TENANT, handMade)).isInstanceOf(RoleNotFoundException.class);
        assertThat(roleService.list(TENANT))
                .extracting(role -> role.name().value())
                .doesNotContain("hand-made");
        // Creating a managed role with the same name does not take the hand-made one over
        assertThatThrownBy(() -> roleService.create(TENANT, handMade, null))
                .isInstanceOf(RoleAlreadyExistsException.class);
        assertThat(adminApi.findRealmRole(TENANT.value(), "hand-made")).isPresent();

        // realm-admin is a realm-management client role: never reachable as a tenant role
        RoleName realmAdmin = new RoleName("realm-admin");
        assertThatThrownBy(() -> roleService.assign(TENANT, kate.id(), realmAdmin))
                .isInstanceOf(RoleNotFoundException.class);

        assertThat(adminApi.userRealmRoles(TENANT.value(), kate.id().value()))
                .extracting(RoleRepresentation::name)
                .doesNotContain("hand-made", "realm-admin");
    }

    @Test
    @DisplayName("A role can't be assigned to the tenant-management service account (I7)")
    void serviceAccountCannotReceiveRoles() {
        RoleName ops = new RoleName("ops");
        roleService.create(TENANT, ops, null);
        UserRepresentation serviceAccount = adminApi.findUserByUsername(
                        TENANT.value(), "service-account-tenant-management")
                .orElseThrow();
        UserId serviceAccountId = new UserId(serviceAccount.id());

        assertThatThrownBy(() -> roleService.assign(TENANT, serviceAccountId, ops))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> roleService.userRoles(TENANT, serviceAccountId))
                .isInstanceOf(UserNotFoundException.class);
        assertThat(adminApi.userRealmRoles(TENANT.value(), serviceAccount.id()))
                .extracting(RoleRepresentation::name)
                .doesNotContain("ops");
    }

    @Test
    @DisplayName("Roles and users of one tenant are invisible to another; the same role name is free there (I5)")
    void rolesAreIsolatedPerTenant() {
        RoleName support = new RoleName("support");
        roleService.create(TENANT, support, "Acme support");
        TenantUser leo = createUser(TENANT, "leo");

        assertThatThrownBy(() -> roleService.get(OTHER_TENANT, support)).isInstanceOf(RoleNotFoundException.class);

        roleService.create(OTHER_TENANT, support, "Globex support");
        // Acme's user ID doesn't exist in globex, even with a role of the same name there
        assertThatThrownBy(() -> roleService.assign(OTHER_TENANT, leo.id(), support))
                .isInstanceOf(UserNotFoundException.class);

        roleService.delete(OTHER_TENANT, support);
        assertThat(roleService.get(TENANT, support).description()).isEqualTo("Acme support");
    }

    private static TenantUser createUser(TenantId tenantId, String username) {
        return userService.create(tenantId, new Username(username), null, null, null, "TempPass1!");
    }
}
