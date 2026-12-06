package io.tech.siose.identityprovider.tenantapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.role.RoleAlreadyExistsException;
import io.tech.siose.identityprovider.role.RoleName;
import io.tech.siose.identityprovider.role.TenantRole;
import io.tech.siose.identityprovider.role.TenantRoleStore;
import io.tech.siose.identityprovider.security.TenantAuthentication;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserStore;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.Username;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * MockMvc tests with the full context and fake, per-tenant role and user stores for
 * {@code /v1/tenants/{tenantId}/roles} and {@code /v1/tenants/{tenantId}/users/{userId}/roles}:
 * role CRUD, idempotent assignment, reserved names (I7), cross-tenant roles and users (I5), I11, and
 * path-to-auth binding.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Tenant API /v1/tenants/{tenantId}/roles and /users/{userId}/roles (plan §5.2, ADR-0008, I5, I7, I11)")
class TenantRoleControllerTest {

    private static final Tenant ACME =
            new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z"));
    private static final Tenant GLOBEX = new Tenant(
            new TenantId("globex"), "Globex Inc", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z"));

    private static final String ALICE = "11111111-1111-1111-1111-111111111111";
    private static final String GLOBEX_USER = "22222222-2222-2222-2222-222222222222";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryRoleStore roleStore;

    @Autowired
    private InMemoryUserStore userStore;

    @BeforeEach
    void resetStores() {
        roleStore.reset();
        userStore.reset();
        userStore.add(ACME.id(), ALICE, "alice");
        userStore.add(GLOBEX.id(), GLOBEX_USER, "gina");
    }

    @Test
    @DisplayName("Creates, lists, gets, assigns (idempotent), unassigns (idempotent) and deletes a role (I11)")
    void fullRoleCrudAndIdempotentAssignment() throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/tenants/acme/roles")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "orders:read", "description": "Read orders"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/tenants/acme/roles/orders:read"))
                .andExpect(jsonPath("$.name").value("orders:read"))
                .andExpect(jsonPath("$.description").value("Read orders"))
                .andReturn();
        assertNoEngineTerms(created.getResponse().getContentAsString());

        createRole(ACME, "billing.admin");

        mockMvc.perform(get("/v1/tenants/acme/roles").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(2))
                .andExpect(jsonPath("$.roles[0].name").value("billing.admin"))
                .andExpect(jsonPath("$.roles[1].name").value("orders:read"));

        mockMvc.perform(get("/v1/tenants/acme/roles/orders:read").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Read orders"));

        String userRoles = "/v1/tenants/acme/users/" + ALICE + "/roles";
        mockMvc.perform(put(userRoles + "/orders:read").with(tenantAuth(ACME))).andExpect(status().isNoContent());
        mockMvc.perform(put(userRoles + "/orders:read").with(tenantAuth(ACME))).andExpect(status().isNoContent());

        MvcResult listed = mockMvc.perform(get(userRoles).with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(1))
                .andExpect(jsonPath("$.roles[0].name").value("orders:read"))
                .andReturn();
        assertNoEngineTerms(listed.getResponse().getContentAsString());

        mockMvc.perform(delete(userRoles + "/orders:read").with(tenantAuth(ACME)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(userRoles + "/orders:read").with(tenantAuth(ACME)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(userRoles).with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(0));
        assertThat(roleStore.calls).containsExactly("assign orders:read", "assign orders:read", "unassign orders:read");

        mockMvc.perform(delete("/v1/tenants/acme/roles/orders:read").with(tenantAuth(ACME)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/v1/tenants/acme/roles/orders:read").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.ROLE_NOT_FOUND.toString()));
    }

    @Test
    @DisplayName(
            "Maps invalid or reserved names and long descriptions to 400, missing role or user to 404, and a duplicate to 409")
    void maps400And404And409ProblemDetails() throws Exception {
        // Malformed name -> 400 on name
        mockMvc.perform(post("/v1/tenants/acme/roles")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "Admin"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("name"));

        // Keycloak built-in name -> 400 on name (I7)
        mockMvc.perform(post("/v1/tenants/acme/roles")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "offline_access"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));

        // Reserved or malformed name in the path -> 400, so built-ins can't even be looked up
        mockMvc.perform(get("/v1/tenants/acme/roles/default-roles-acme").with(tenantAuth(ACME)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        mockMvc.perform(put("/v1/tenants/acme/users/" + ALICE + "/roles/uma_authorization")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));

        // Description too long -> 400 on description
        mockMvc.perform(post("/v1/tenants/acme/roles")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "verbose", "description": "%s"}
                                """.formatted("x".repeat(256))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("description"));

        // Missing role -> 404, also when assigning it
        mockMvc.perform(get("/v1/tenants/acme/roles/missing").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.ROLE_NOT_FOUND.toString()));
        mockMvc.perform(put("/v1/tenants/acme/users/" + ALICE + "/roles/missing")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.ROLE_NOT_FOUND.toString()));

        // Missing user -> 404
        createRole(ACME, "support");
        mockMvc.perform(put("/v1/tenants/acme/users/00000000-0000-0000-0000-000000000000/roles/support")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_NOT_FOUND.toString()));

        // Duplicate role -> 409
        mockMvc.perform(post("/v1/tenants/acme/roles")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "support"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ProblemTypes.ROLE_ALREADY_EXISTS.toString()));
        assertThat(roleStore.calls).isEmpty();
    }

    @Test
    @DisplayName("Another tenant's role and user are 404; the same role name is free in each tenant (I5)")
    void rolesAndUsersOfAnotherTenantAreNotFound() throws Exception {
        createRole(GLOBEX, "support");

        mockMvc.perform(get("/v1/tenants/acme/roles/support").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/tenants/acme/roles/support").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound());

        createRole(ACME, "support");
        String globexUserRoles = "/v1/tenants/acme/users/" + GLOBEX_USER + "/roles";
        mockMvc.perform(get(globexUserRoles).with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_NOT_FOUND.toString()));
        mockMvc.perform(put(globexUserRoles + "/support").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_NOT_FOUND.toString()));
        mockMvc.perform(delete(globexUserRoles + "/support").with(tenantAuth(ACME)))
                .andExpect(status().isNotFound());

        assertThat(roleStore.calls).isEmpty();
        mockMvc.perform(get("/v1/tenants/globex/roles/support").with(tenantAuth(GLOBEX)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Requires authentication (401) and rejects mismatched tenant path (403) on both resources")
    void enforcesAuthenticationAndTenantPathBinding() throws Exception {
        mockMvc.perform(get("/v1/tenants/acme/roles"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mockMvc.perform(get("/v1/tenants/acme/users/" + ALICE + "/roles")).andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/tenants/globex/roles").with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mockMvc.perform(put("/v1/tenants/globex/users/" + GLOBEX_USER + "/roles/support")
                        .with(tenantAuth(ACME)))
                .andExpect(status().isForbidden());
    }

    private void createRole(Tenant tenant, String name) throws Exception {
        mockMvc.perform(post("/v1/tenants/" + tenant.id().value() + "/roles")
                        .with(tenantAuth(tenant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "%s"}
                                """.formatted(name)))
                .andExpect(status().isCreated());
    }

    private static void assertNoEngineTerms(String json) {
        assertThat(json).doesNotContainIgnoringCase("realm").doesNotContainIgnoringCase("keycloak");
    }

    private static RequestPostProcessor tenantAuth(Tenant tenant) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("service-account-tenant-management")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        TenantAuthentication auth =
                new TenantAuthentication(jwt, tenant, List.of(new SimpleGrantedAuthority("ROLE_tenant_management")));
        return SecurityMockMvcRequestPostProcessors.authentication(auth);
    }

    @TestConfiguration
    static class FakeStoresConfiguration {

        @Bean
        @Primary
        InMemoryRoleStore inMemoryRoleStore() {
            return new InMemoryRoleStore();
        }

        @Bean
        @Primary
        InMemoryUserStore inMemoryRoleTestUserStore() {
            return new InMemoryUserStore();
        }
    }

    /** Roles and assignments per tenant, like one Keycloak realm per tenant. Records assign/unassign calls. */
    static class InMemoryRoleStore implements TenantRoleStore {

        private final Map<TenantId, Map<RoleName, TenantRole>> rolesByTenant = new HashMap<>();
        private final Map<TenantId, Map<UserId, Set<RoleName>>> assignmentsByTenant = new HashMap<>();
        private final List<String> calls = new ArrayList<>();

        void reset() {
            rolesByTenant.clear();
            assignmentsByTenant.clear();
            calls.clear();
        }

        private Map<RoleName, TenantRole> roles(TenantId tenantId) {
            return rolesByTenant.computeIfAbsent(tenantId, ignored -> new LinkedHashMap<>());
        }

        private Set<RoleName> assignments(TenantId tenantId, UserId userId) {
            return assignmentsByTenant
                    .computeIfAbsent(tenantId, ignored -> new HashMap<>())
                    .computeIfAbsent(userId, ignored -> new LinkedHashSet<>());
        }

        @Override
        public Optional<TenantRole> find(TenantId tenantId, RoleName name) {
            return Optional.ofNullable(roles(tenantId).get(name));
        }

        @Override
        public List<TenantRole> list(TenantId tenantId) {
            return List.copyOf(roles(tenantId).values());
        }

        @Override
        public TenantRole create(TenantId tenantId, RoleName name, String description) {
            if (roles(tenantId).containsKey(name)) {
                throw new RoleAlreadyExistsException(name.value());
            }
            TenantRole role = new TenantRole(name, description);
            roles(tenantId).put(name, role);
            return role;
        }

        @Override
        public void delete(TenantId tenantId, RoleName name) {
            roles(tenantId).remove(name);
            assignmentsByTenant.getOrDefault(tenantId, Map.of()).values().forEach(set -> set.remove(name));
        }

        @Override
        public List<TenantRole> userRoles(TenantId tenantId, UserId userId) {
            Set<RoleName> assigned = assignments(tenantId, userId);
            return roles(tenantId).values().stream()
                    .filter(role -> assigned.contains(role.name()))
                    .toList();
        }

        @Override
        public void assign(TenantId tenantId, UserId userId, RoleName name) {
            calls.add("assign " + name.value());
            assignments(tenantId, userId).add(name);
        }

        @Override
        public void unassign(TenantId tenantId, UserId userId, RoleName name) {
            calls.add("unassign " + name.value());
            assignments(tenantId, userId).remove(name);
        }
    }

    /** Only lookups are needed here: users are seeded per tenant. */
    static class InMemoryUserStore implements TenantUserStore {

        private final Map<TenantId, Map<UserId, TenantUser>> usersByTenant = new HashMap<>();

        void reset() {
            usersByTenant.clear();
        }

        void add(TenantId tenantId, String id, String username) {
            UserId userId = new UserId(id);
            usersByTenant
                    .computeIfAbsent(tenantId, ignored -> new HashMap<>())
                    .put(userId, new TenantUser(userId, new Username(username), null, null, null, true, false));
        }

        @Override
        public Optional<TenantUser> find(TenantId tenantId, UserId userId) {
            return Optional.ofNullable(
                    usersByTenant.getOrDefault(tenantId, Map.of()).get(userId));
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
}
