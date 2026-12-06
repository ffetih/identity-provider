package io.tech.siose.identityprovider.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Snapshot tests of the generated Operator API and Tenant API OpenAPI specifications and invariant
 * I11 for public API schemas. Run with {@code -Dopenapi.update=true} to refresh the committed YAML
 * files under {@code docs/api/}.
 */
@SpringBootTest(properties = {"springdoc.api-docs.enabled=true", "springdoc.cache.disabled=true"})
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("OpenAPI spec snapshots and I11 schema checks")
class OpenApiSnapshotTest {

    private static final Path OPERATOR_SNAPSHOT = Path.of("docs/api/operator-api.yaml");
    private static final Path TENANT_SNAPSHOT = Path.of("docs/api/tenant-api.yaml");

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("Generated Operator API OpenAPI spec matches committed snapshot and contains no engine terms (I11)")
    void operatorApiSpecMatchesSnapshotAndEnforcesI11() throws Exception {
        assertSpecMatchesSnapshot("/v3/api-docs.yaml/operator", OPERATOR_SNAPSHOT);
    }

    @Test
    @DisplayName("Generated Tenant API OpenAPI spec matches committed snapshot and contains no engine terms (I11)")
    void tenantApiSpecMatchesSnapshotAndEnforcesI11() throws Exception {
        assertSpecMatchesSnapshot("/v3/api-docs.yaml/tenant", TENANT_SNAPSHOT);
    }

    @Test
    @DisplayName("Requesting tenant spec before operator spec does not corrupt operator title or security scheme")
    void groupCustomizersDoNotShareMutableState() throws Exception {
        String tenantSpec = mockMvc.perform(get("/v3/api-docs.yaml/tenant"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        String operatorSpec = mockMvc.perform(get("/v3/api-docs.yaml/operator"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(tenantSpec).contains("identity-provider Tenant API").contains("tenantBearer");
        assertThat(operatorSpec)
                .contains("identity-provider Operator API")
                .contains("operatorBearer")
                .doesNotContain("tenantBearer");
    }

    private void assertSpecMatchesSnapshot(String endpoint, Path snapshotPath) throws Exception {
        String generated = mockMvc.perform(get(endpoint))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("\r\n", "\n");

        assertThat(generated).doesNotContainIgnoringCase("realm").doesNotContainIgnoringCase("keycloak");

        if (Boolean.getBoolean("openapi.update")) {
            Files.createDirectories(snapshotPath.getParent());
            Files.writeString(snapshotPath, generated, StandardCharsets.UTF_8);
            return;
        }

        assertThat(snapshotPath)
                .as("Snapshot file missing; run ./mvnw test -Dtest=OpenApiSnapshotTest -Dopenapi.update=true")
                .exists();
        String committed =
                Files.readString(snapshotPath, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(generated)
                .as("OpenAPI spec drifted from %s; review the diff and run with -Dopenapi.update=true", snapshotPath)
                .isEqualTo(committed);
    }
}
