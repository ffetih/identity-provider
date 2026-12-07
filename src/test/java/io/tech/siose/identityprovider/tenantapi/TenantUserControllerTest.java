package io.tech.siose.identityprovider.tenantapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.security.TenantAuthentication;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserStore;
import io.tech.siose.identityprovider.user.UserAlreadyExistsException;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.UserNotFoundException;
import io.tech.siose.identityprovider.user.Username;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
 * MockMvc tests with the full context and a fake, per-tenant {@link TenantUserStore} for
 * {@code /v1/tenants/{tenantId}/users}, covering CRUD, temporary passwords (plan §4.4), I10
 * (passwords never returned or logged), I11 (no engine terms), cross-tenant user IDs, and
 * path-to-auth binding.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Tenant API /v1/tenants/{tenantId}/users (plan §5.2, §4.4, I5, I10, I11)")
class TenantUserControllerTest {

    private static final Tenant ACME =
            new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z"));
    private static final Tenant GLOBEX = new Tenant(
            new TenantId("globex"), "Globex Inc", TenantStatus.ACTIVE, Instant.parse("2026-12-06T00:00:00Z"));

    private static final String FIRST_PASSWORD = "First-Temp-Pass-1!";
    private static final String SECOND_PASSWORD = "Second-Temp-Pass-2!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryUserStore fakeStore;

    @BeforeEach
    void resetStore() {
        fakeStore.reset();
    }

    @Test
    @DisplayName(
            "Creates, lists, searches, gets, updates, sets a temporary password, and deletes a user without leaking passwords, emails or engine terms (I10, I11)")
    void fullCrudWithoutLeakingPasswordsOrEngineTerms(CapturedOutput output) throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@acme.com",
                                  "firstName": "Alice",
                                  "lastName": "Smith",
                                  "temporaryPassword": "%s"
                                }
                                """.formatted(FIRST_PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/v1/tenants/acme/users/")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@acme.com"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.passwordChangeRequired").value(true))
                .andExpect(jsonPath("$.temporaryPassword").doesNotExist())
                .andReturn();
        String body = created.getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        assertThat(created.getResponse().getHeader("Location")).isEqualTo("/v1/tenants/acme/users/" + id);
        assertThat(body).doesNotContain(FIRST_PASSWORD);
        assertNoEngineTerms(body);

        createUser(ACME, "bob", "bob@acme.com");

        mockMvc.perform(get("/v1/tenants/acme/users").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(2))
                .andExpect(jsonPath("$.users[0].username").value("alice"))
                .andExpect(jsonPath("$.users[1].username").value("bob"));

        mockMvc.perform(get("/v1/tenants/acme/users").param("search", "ali").with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(1))
                .andExpect(jsonPath("$.users[0].id").value(id));

        mockMvc.perform(get("/v1/tenants/acme/users/" + id).with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.firstName").value("Alice"));

        mockMvc.perform(put("/v1/tenants/acme/users/" + id)
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "alicia@acme.com",
                                  "firstName": "Alicia",
                                  "lastName": "Smith",
                                  "enabled": false
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("alicia@acme.com"))
                .andExpect(jsonPath("$.firstName").value("Alicia"))
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(put("/v1/tenants/acme/users/" + id + "/password")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"temporaryPassword": "%s"}
                                """.formatted(SECOND_PASSWORD)))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        assertThat(fakeStore.lastTemporaryPassword).isEqualTo(SECOND_PASSWORD);

        mockMvc.perform(delete("/v1/tenants/acme/users/" + id).with(tenantAuth(ACME)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/v1/tenants/acme/users/" + id).with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_NOT_FOUND.toString()));

        // Passwords never appear in logs (I10); logs identify users by ID only, never by username,
        // e-mail or name (ADR-0016, data minimisation)
        assertThat(output.getAll())
                .doesNotContain(FIRST_PASSWORD)
                .doesNotContain(SECOND_PASSWORD)
                .doesNotContain("alice@acme.com")
                .doesNotContain("alicia@acme.com")
                .doesNotContain("'alice'")
                .doesNotContain("Smith");
    }

    @Test
    @DisplayName("Maps invalid input to 400, a missing user to 404, and a duplicate user to 409")
    void maps400And404And409ProblemDetails() throws Exception {
        // Invalid username (uppercase) -> 400 on username
        mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "Alice", "temporaryPassword": "%s"}
                                """.formatted(FIRST_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("username"));

        // Reserved service-account prefix -> 400 on username (ADR-0007)
        mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "service-account-spoof", "temporaryPassword": "%s"}
                                """.formatted(FIRST_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("username"));

        // Malformed email -> 400 on email
        mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "carol", "email": "not-an-email", "temporaryPassword": "%s"}
                                """.formatted(FIRST_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("email"));

        // Missing temporary password -> 400 on temporaryPassword
        mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "carol"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("temporaryPassword"));

        // Missing user -> 404
        String missing = "/v1/tenants/acme/users/00000000-0000-0000-0000-000000000000";
        mockMvc.perform(get(missing).with(tenantAuth(ACME)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_NOT_FOUND.toString()));

        // Duplicate user -> 409
        createUser(ACME, "dave", "dave@acme.com");
        mockMvc.perform(post("/v1/tenants/acme/users")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "dave", "temporaryPassword": "%s"}
                                """.formatted(FIRST_PASSWORD)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ProblemTypes.USER_ALREADY_EXISTS.toString()));
    }

    @Test
    @DisplayName("PUT without enabled or a password reset without a password is 400 and changes nothing")
    void rejectsIncompleteUpdatesWithoutSideEffects() throws Exception {
        String id = createUser(ACME, "erin", "erin@acme.com");

        mockMvc.perform(put("/v1/tenants/acme/users/" + id)
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"firstName": "Erin"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("enabled"));

        mockMvc.perform(put("/v1/tenants/acme/users/" + id + "/password")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"temporaryPassword": "  "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("temporaryPassword"));

        mockMvc.perform(get("/v1/tenants/acme/users/" + id).with(tenantAuth(ACME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        assertThat(fakeStore.lastTemporaryPassword).isNull();
    }

    @Test
    @DisplayName("A user ID from another tenant is 404 on get, update, password and delete, and that user is untouched")
    void userIdFromAnotherTenantIsNotFound() throws Exception {
        String globexUser = createUser(GLOBEX, "frank", "frank@globex.com");
        String path = "/v1/tenants/acme/users/" + globexUser;

        mockMvc.perform(get(path).with(tenantAuth(ACME))).andExpect(status().isNotFound());
        mockMvc.perform(put(path)
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled": false}
                                """))
                .andExpect(status().isNotFound());
        mockMvc.perform(put(path + "/password")
                        .with(tenantAuth(ACME))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"temporaryPassword": "%s"}
                                """.formatted(SECOND_PASSWORD)))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(path).with(tenantAuth(ACME))).andExpect(status().isNotFound());

        mockMvc.perform(get("/v1/tenants/globex/users/" + globexUser).with(tenantAuth(GLOBEX)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        assertThat(fakeStore.lastTemporaryPassword).isNull();
    }

    @Test
    @DisplayName("Requires authentication (401) and rejects mismatched tenant path (403)")
    void enforcesAuthenticationAndTenantPathBinding() throws Exception {
        mockMvc.perform(get("/v1/tenants/acme/users"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/v1/tenants/globex/users").with(tenantAuth(ACME)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    private String createUser(Tenant tenant, String username, String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/v1/tenants/" + tenant.id().value() + "/users")
                        .with(tenantAuth(tenant))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "%s", "email": "%s", "temporaryPassword": "%s"}
                                """.formatted(username, email, FIRST_PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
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
    static class FakeUserStoreConfiguration {

        @Bean
        @Primary
        InMemoryUserStore inMemoryUserStore() {
            return new InMemoryUserStore();
        }
    }

    /** Keeps users per tenant, like one Keycloak realm per tenant. */
    static class InMemoryUserStore implements TenantUserStore {

        private final Map<TenantId, Map<UserId, TenantUser>> usersByTenant = new HashMap<>();
        private String lastTemporaryPassword;

        void reset() {
            usersByTenant.clear();
            lastTemporaryPassword = null;
        }

        private Map<UserId, TenantUser> users(TenantId tenantId) {
            return usersByTenant.computeIfAbsent(tenantId, ignored -> new LinkedHashMap<>());
        }

        @Override
        public Optional<TenantUser> find(TenantId tenantId, UserId userId) {
            return Optional.ofNullable(users(tenantId).get(userId));
        }

        @Override
        public List<TenantUser> list(TenantId tenantId, String search) {
            return users(tenantId).values().stream()
                    .filter(user -> search == null
                            || user.username().value().contains(search)
                            || (user.email() != null && user.email().contains(search)))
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
            if (users(tenantId).values().stream()
                    .anyMatch(user -> user.username().equals(username))) {
                throw new UserAlreadyExistsException(username.value());
            }
            UserId id = new UserId(UUID.randomUUID().toString());
            TenantUser user = new TenantUser(id, username, email, firstName, lastName, true, true);
            users(tenantId).put(id, user);
            return user;
        }

        @Override
        public TenantUser update(
                TenantId tenantId, UserId userId, String email, String firstName, String lastName, boolean enabled) {
            TenantUser existing = find(tenantId, userId).orElseThrow(() -> new UserNotFoundException(userId.value()));
            TenantUser updated = new TenantUser(
                    userId,
                    existing.username(),
                    email != null ? email : existing.email(),
                    firstName != null ? firstName : existing.firstName(),
                    lastName != null ? lastName : existing.lastName(),
                    enabled,
                    existing.passwordChangeRequired());
            users(tenantId).put(userId, updated);
            return updated;
        }

        @Override
        public void setTemporaryPassword(TenantId tenantId, UserId userId, String temporaryPassword) {
            lastTemporaryPassword = temporaryPassword;
        }

        @Override
        public void delete(TenantId tenantId, UserId userId) {
            users(tenantId).remove(userId);
        }
    }
}
