package io.tech.siose.identityprovider.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifies that springdoc OpenAPI endpoints are disabled by default independently of Spring
 * Security (filters are disabled here so only springdoc's own {@code enabled=false} flag applies).
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("OpenAPI endpoints are disabled by default")
class OpenApiDisabledByDefaultTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /v3/api-docs and group YAML endpoints return 404 with default configuration")
    void apiDocsEndpointsReturn404ByDefault() throws Exception {
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
        mockMvc.perform(get("/v3/api-docs.yaml/operator")).andExpect(status().isNotFound());
        mockMvc.perform(get("/v3/api-docs.yaml/tenant")).andExpect(status().isNotFound());
    }
}
