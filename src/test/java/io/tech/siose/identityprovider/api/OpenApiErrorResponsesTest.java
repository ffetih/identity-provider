package io.tech.siose.identityprovider.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of {@link OpenApiErrorResponses}: which error responses each operation gets, the shared
 * components, the fail-fast guard for undocumented operations, and that the table matches the
 * committed specs exactly.
 */
@DisplayName("OpenAPI error responses per operation (ADR-0009)")
class OpenApiErrorResponsesTest {

    private static final Pattern OPERATION_ID = Pattern.compile("operationId: (\\S+)");

    @Test
    @DisplayName(
            "Adds the shared Problem schema and the seven error responses, with X-Correlation-Id on all and Retry-After on 503")
    void addsSharedComponents() {
        Components components = new Components();
        OpenApiErrorResponses.apply(new OpenAPI(), components, "Forbidden here");

        assertThat(components.getSchemas()).containsKey(OpenApiErrorResponses.PROBLEM_SCHEMA);
        assertThat(components.getResponses())
                .containsOnlyKeys(
                        "BadRequest",
                        "Unauthorized",
                        "Forbidden",
                        "NotFound",
                        "Conflict",
                        "BadGateway",
                        "ServiceUnavailable");
        assertThat(components.getResponses().get("Forbidden").getDescription()).isEqualTo("Forbidden here");
        assertThat(components.getResponses().get("ServiceUnavailable").getHeaders())
                .containsKey("Retry-After");
        assertThat(components.getResponses().values())
                .allSatisfy(response -> assertThat(response.getHeaders()).containsKey("X-Correlation-Id"));
        assertThat(components.getResponses().get("NotFound").getContent())
                .containsKey(OpenApiErrorResponses.PROBLEM_MEDIA_TYPE);
    }

    @Test
    @DisplayName("Each operation gets 401, 403, 503, its own errors, and 502 unless it never calls the engine")
    void addsOperationSpecificErrors() {
        Operation getUser = operation("getTenantUser");
        Operation createRole = operation("createTenantRole");
        Operation configuration = operation("getTenantConfiguration");
        OpenAPI openApi = new OpenAPI()
                .paths(new Paths()
                        .addPathItem("/users/{userId}", new PathItem().get(getUser))
                        .addPathItem("/roles", new PathItem().post(createRole))
                        .addPathItem("/configuration", new PathItem().get(configuration)));

        OpenApiErrorResponses.apply(openApi, new Components(), "Forbidden");

        assertThat(getUser.getResponses()).containsOnlyKeys("200", "401", "403", "404", "502", "503");
        assertThat(createRole.getResponses()).containsOnlyKeys("200", "400", "401", "403", "409", "502", "503");
        assertThat(configuration.getResponses()).containsOnlyKeys("200", "401", "403", "503");
        assertThat(getUser.getResponses().get("404").get$ref()).isEqualTo("#/components/responses/NotFound");
    }

    @Test
    @DisplayName("An operation missing from the table fails spec generation")
    void undocumentedOperationFailsFast() {
        OpenAPI openApi = new OpenAPI()
                .paths(new Paths().addPathItem("/new", new PathItem().get(operation("brandNewOperation"))));

        assertThatThrownBy(() -> OpenApiErrorResponses.apply(openApi, new Components(), "Forbidden"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("brandNewOperation");
    }

    @Test
    @DisplayName("The table lists exactly the operations of the committed Operator and Tenant specs")
    void tableMatchesCommittedSpecs() throws IOException {
        Set<String> specOperations = new HashSet<>();
        specOperations.addAll(operationIds(Path.of("docs/api/operator-api.yaml")));
        specOperations.addAll(operationIds(Path.of("docs/api/tenant-api.yaml")));

        assertThat(OpenApiErrorResponses.ERRORS_BY_OPERATION.keySet()).isEqualTo(specOperations);
    }

    private static Set<String> operationIds(Path spec) throws IOException {
        Set<String> ids = new HashSet<>();
        Matcher matcher = OPERATION_ID.matcher(Files.readString(spec));
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return ids;
    }

    private static Operation operation(String operationId) {
        return new Operation()
                .operationId(operationId)
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
    }
}
