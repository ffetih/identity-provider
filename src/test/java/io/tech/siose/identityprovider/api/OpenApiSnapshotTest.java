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
 * Snapshot test of the generated Operator API OpenAPI specification and invariant I11 for public
 * API schemas. Run with {@code -Dopenapi.update=true} to refresh {@code docs/api/operator-api.yaml}.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("Operator API OpenAPI spec snapshot and I11 schema check")
class OpenApiSnapshotTest {

    private static final Path SNAPSHOT_PATH = Path.of("docs/api/operator-api.yaml");

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("Generated Operator API OpenAPI spec matches committed snapshot and contains no engine terms (I11)")
    void operatorApiSpecMatchesSnapshotAndEnforcesI11() throws Exception {
        String generated = mockMvc.perform(get("/v3/api-docs.yaml/operator"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("\r\n", "\n");

        assertThat(generated).doesNotContainIgnoringCase("realm").doesNotContainIgnoringCase("keycloak");

        if (Boolean.getBoolean("openapi.update")) {
            Files.createDirectories(SNAPSHOT_PATH.getParent());
            Files.writeString(SNAPSHOT_PATH, generated, StandardCharsets.UTF_8);
            return;
        }

        assertThat(SNAPSHOT_PATH)
                .as("Snapshot file missing; run ./mvnw test -Dtest=OpenApiSnapshotTest -Dopenapi.update=true")
                .exists();
        String committed =
                Files.readString(SNAPSHOT_PATH, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(generated)
                .as("OpenAPI spec drifted from %s; review the diff and run with -Dopenapi.update=true", SNAPSHOT_PATH)
                .isEqualTo(committed);
    }
}
