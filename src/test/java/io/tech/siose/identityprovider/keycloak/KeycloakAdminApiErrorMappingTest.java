package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import io.tech.siose.identityprovider.shared.EngineHttpClients;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Unit tests of how {@link KeycloakAdminApi} turns Keycloak answers and connection failures into
 * exception types (ADR-0009): 400 carries the named field, 409 is a conflict, other errors stay a
 * generic admin error, and an unreachable Keycloak is "unavailable". No container needed.
 */
@DisplayName("KeycloakAdminApi error mapping: 400, 409, 5xx and unreachable (ADR-0009)")
class KeycloakAdminApiErrorMappingTest {

    private static final String USER_URL = "http://keycloak.test/admin/realms/acme/users/u1";

    private MockRestServiceServer server;
    private KeycloakAdminApi adminApi;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://keycloak.test");
        server = MockRestServiceServer.bindTo(builder).build();
        adminApi = new KeycloakAdminApi(builder.build(), "test-token");
    }

    @Test
    @DisplayName("A 400 naming a field becomes KeycloakBadRequestException with that field")
    void badRequestCarriesTheNamedField() {
        server.expect(requestTo(USER_URL))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(
                        withBadRequest().contentType(MediaType.APPLICATION_JSON).body("""
                                {"field":"firstName","errorMessage":"error-person-name-invalid-character","params":["firstName","A<"]}
                                """));

        assertThatThrownBy(() -> adminApi.updateUser("acme", "u1", null, "A<", null, true))
                .isInstanceOfSatisfying(
                        KeycloakBadRequestException.class,
                        ex -> assertThat(ex.field()).isEqualTo("firstName"));
    }

    @Test
    @DisplayName("The exception message keeps the status and Keycloak's error key, never the rejected value (ADR-0016)")
    void messageNeverCarriesTheRejectedValue() {
        server.expect(requestTo(USER_URL))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(
                        withBadRequest().contentType(MediaType.APPLICATION_JSON).body("""
                                {"field":"email","errorMessage":"invalidEmailMessage","params":["email","alice.private@example.com"]}
                                """));

        assertThatThrownBy(() -> adminApi.updateUser("acme", "u1", "alice.private@example.com", null, null, true))
                .isInstanceOf(KeycloakBadRequestException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageContaining("invalidEmailMessage")
                .hasMessageNotContaining("alice.private@example.com");
    }

    @Test
    @DisplayName("errorKey keeps only short, plain error keys")
    void errorKeyKeepsOnlyShortPlainKeys() {
        assertThat(KeycloakAdminApi.errorKey("{\"errorMessage\":\"User exists with same email\"}"))
                .isEqualTo("User exists with same email");
        assertThat(KeycloakAdminApi.errorKey(
                        "{\"error\":\"invalidPasswordMinLengthMessage\",\"error_description\":\"x\"}"))
                .isEqualTo("invalidPasswordMinLengthMessage");
        assertThat(KeycloakAdminApi.errorKey("{\"errorMessage\":\"bad value: a@b.c\"}"))
                .isNull();
        assertThat(KeycloakAdminApi.errorKey("not json")).isNull();
        assertThat(KeycloakAdminApi.errorKey(null)).isNull();
    }

    @Test
    @DisplayName("A 400 naming no field (e.g. password policy) becomes KeycloakBadRequestException without a field")
    void badRequestWithoutFieldHasNullField() {
        server.expect(requestTo(USER_URL + "/reset-password"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(
                        withBadRequest().contentType(MediaType.APPLICATION_JSON).body("""
                                {"error":"invalidPasswordMinLengthMessage","error_description":"Invalid password: minimum length 12."}
                                """));

        assertThatThrownBy(() -> adminApi.resetUserPassword("acme", "u1", "short"))
                .isInstanceOfSatisfying(
                        KeycloakBadRequestException.class,
                        ex -> assertThat(ex.field()).isNull());
    }

    @Test
    @DisplayName("A 409 on any call becomes KeycloakConflictException")
    void conflictBecomesKeycloakConflictException() {
        server.expect(requestTo(USER_URL))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.CONFLICT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errorMessage\":\"User exists with same email\"}"));

        assertThatThrownBy(() -> adminApi.updateUser("acme", "u1", "taken@acme.com", null, null, true))
                .isInstanceOf(KeycloakConflictException.class);
    }

    @Test
    @DisplayName("A 5xx stays a generic KeycloakAdminException, neither bad request nor conflict")
    void serverErrorStaysGenericAdminException() {
        server.expect(requestTo(USER_URL)).andExpect(method(HttpMethod.DELETE)).andRespond(withServerError());

        assertThatThrownBy(() -> adminApi.deleteUser("acme", "u1"))
                .isExactlyInstanceOf(KeycloakAdminException.class)
                .hasMessageContaining("HTTP 500");
    }

    @Test
    @DisplayName("An unreachable Keycloak (refused or dropped connection) becomes KeycloakUnavailableException")
    void connectionRefusedBecomesUnavailable() {
        // Nothing listens on port 1. Linux refuses at once; a firewall (or WSL's mirrored network)
        // drops the packets instead, and then the connect timeout decides how long this takes.
        KeycloakAdminApi unreachable = new KeycloakAdminApi(engineClient("http://127.0.0.1:1"), "test-token");

        assertThatThrownBy(() -> unreachable.deleteUser("acme", "u1"))
                .isInstanceOf(KeycloakUnavailableException.class)
                .hasMessageContaining("DELETE /admin/realms/acme/users/u1");
    }

    @Test
    @DisplayName("A Keycloak that accepts the connection but never answers becomes unavailable after the read timeout")
    void silentKeycloakBecomesUnavailableAfterReadTimeout() throws Exception {
        // The socket listens but never accepts or answers: the OS completes the handshake from its
        // backlog, the request is sent, and no response ever comes, like a frozen engine.
        try (ServerSocket silent = new ServerSocket(0)) {
            KeycloakAdminApi frozen =
                    new KeycloakAdminApi(engineClient("http://127.0.0.1:" + silent.getLocalPort()), "test-token");
            long start = System.nanoTime();

            assertThatThrownBy(() -> frozen.deleteUser("acme", "u1"))
                    .isInstanceOf(KeycloakUnavailableException.class)
                    .hasMessageContaining("DELETE /admin/realms/acme/users/u1");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        }
    }

    /** A client with the production factory but short timeouts, so failures show up in milliseconds. */
    private static RestClient engineClient(String baseUrl) {
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(EngineHttpClients.requestFactory(Duration.ofMillis(500), Duration.ofMillis(500)))
                .build();
    }

    @Test
    @DisplayName("errorField reads the field name from a Keycloak error body, or null")
    void errorFieldParsesKeycloakErrorBodies() {
        assertThat(KeycloakAdminApi.errorField("{\"field\": \"email\", \"errorMessage\": \"invalidEmailMessage\"}"))
                .isEqualTo("email");
        assertThat(KeycloakAdminApi.errorField("{\"error\":\"invalid_request\"}"))
                .isNull();
        assertThat(KeycloakAdminApi.errorField("")).isNull();
        assertThat(KeycloakAdminApi.errorField(null)).isNull();
    }
}
