package io.tech.siose.identityprovider.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.keycloak.KeycloakTestExceptions;
import io.tech.siose.identityprovider.tenant.TenantAlreadyExistsException;
import io.tech.siose.identityprovider.tenant.TenantNotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Verifies RFC 9457 ProblemDetail error responses across MVC and Spring Security filters, including invariant I11. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ApiExceptionHandlerTest.ErrorTestController.class)
@DisplayName("API error responses (RFC 9457 ProblemDetail)")
class ApiExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    private static RequestPostProcessor operatorJwt() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_operator"));
    }

    @Test
    @DisplayName("Validation failure returns 400 ProblemDetail with sorted field errors")
    void validationErrorReturns400WithFieldErrors() throws Exception {
        mockMvc.perform(post("/v1/operator/test-errors/validate")
                        .with(operatorJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"\",\"tenantId\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION_FAILED.toString()))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.instance").value("/v1/operator/test-errors/validate"))
                .andExpect(jsonPath("$.errors[0].field").value("displayName"))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty())
                .andExpect(jsonPath("$.errors[1].field").value("tenantId"))
                .andExpect(jsonPath("$.errors[1].message").isNotEmpty());
    }

    @Test
    @DisplayName("Missing tenant returns 404 ProblemDetail with tenant-not-found type")
    void tenantNotFoundReturns404ProblemDetail() throws Exception {
        mockMvc.perform(get("/v1/operator/test-errors/not-found").with(operatorJwt()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_NOT_FOUND.toString()))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value(containsString("acme")));
    }

    @Test
    @DisplayName("Duplicate tenant returns 409 ProblemDetail with tenant-already-exists type")
    void tenantAlreadyExistsReturns409ProblemDetail() throws Exception {
        mockMvc.perform(get("/v1/operator/test-errors/already-exists").with(operatorJwt()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.TENANT_ALREADY_EXISTS.toString()))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value(containsString("acme")));
    }

    @Test
    @DisplayName("Keycloak admin error returns 502 ProblemDetail with correlationId and hides engine terms (I11)")
    void keycloakAdminExceptionReturns502WithoutLeakingEngineTerms() throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/v1/operator/test-errors/backend-admin").with(operatorJwt()))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDENTITY_BACKEND_ERROR.toString()))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.detail").value("The identity engine did not respond as expected."))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContainIgnoringCase("keycloak").doesNotContainIgnoringCase("realm");
    }

    @Test
    @DisplayName("Keycloak token error returns 502 ProblemDetail with correlationId and hides engine terms (I11)")
    void keycloakTokenExceptionReturns502WithoutLeakingEngineTerms() throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/v1/operator/test-errors/backend-token").with(operatorJwt()))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDENTITY_BACKEND_ERROR.toString()))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContainIgnoringCase("keycloak").doesNotContainIgnoringCase("realm");
    }

    @Test
    @DisplayName(
            "Unreachable identity engine returns 503 ProblemDetail with Retry-After and hides engine terms (ADR-0009, I11)")
    void unavailableBackendReturns503WithRetryAfter() throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/v1/operator/test-errors/backend-unavailable").with(operatorJwt()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, ProblemTypes.RETRY_AFTER_SECONDS))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.IDENTITY_BACKEND_UNAVAILABLE.toString()))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContainIgnoringCase("keycloak").doesNotContainIgnoringCase("realm");
    }

    @Test
    @DisplayName("Security filter 401 returns ProblemDetail and preserves WWW-Authenticate header")
    void security401ReturnsProblemDetailAndPreservesWwwAuthenticate() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami"))
                .andExpect(status().isUnauthorized())
                // A bare challenge: no resource_metadata pointing at a path the public door doesn't route.
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.UNAUTHORIZED.toString()))
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    @DisplayName("Security filter 403 returns ProblemDetail on operator and fallback chains")
    void security403ReturnsProblemDetail() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_viewer"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.FORBIDDEN.toString()))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(get("/v1/other"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.FORBIDDEN.toString()))
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    @DisplayName("Unsupported HTTP method returns 405 ProblemDetail via Spring MVC handler")
    void methodNotAllowedReturns405ProblemDetail() throws Exception {
        mockMvc.perform(delete("/v1/operator/whoami").with(operatorJwt()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    @DisplayName("AccessDeniedException thrown inside MVC is rethrown to Spring Security as 403 ProblemDetail")
    void accessDeniedInsideControllerReturns403Not500() throws Exception {
        mockMvc.perform(get("/v1/operator/test-errors/access-denied").with(operatorJwt()))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.FORBIDDEN.toString()))
                .andExpect(jsonPath("$.status").value(403));
    }

    @RestController
    @RequestMapping("/v1/operator/test-errors")
    static class ErrorTestController {

        @PostMapping("/validate")
        void validate(@Valid @RequestBody SampleRequest request) {}

        @GetMapping("/not-found")
        void notFound() {
            throw new TenantNotFoundException("acme");
        }

        @GetMapping("/already-exists")
        void alreadyExists() {
            throw new TenantAlreadyExistsException("acme");
        }

        @GetMapping("/backend-admin")
        void keycloakAdmin() {
            throw KeycloakTestExceptions.adminException(
                    "GET /admin/realms/acme/clients failed on Keycloak (HTTP 500): internal error");
        }

        @GetMapping("/backend-token")
        void keycloakToken() {
            throw KeycloakTestExceptions.tokenException("Keycloak master realm token endpoint failed (HTTP 503)");
        }

        @GetMapping("/backend-unavailable")
        void keycloakUnavailable() {
            throw KeycloakTestExceptions.unavailableException("GET /admin/realms/acme failed: Keycloak unreachable");
        }

        @GetMapping("/access-denied")
        void accessDenied() {
            throw new AccessDeniedException("method-level denial");
        }

        record SampleRequest(
                @NotBlank String tenantId, @NotBlank String displayName) {}
    }
}
