package io.tech.siose.identityprovider.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Documents the RFC 9457 error responses of every operation in the OpenAPI specs. Each operation's
 * errors are listed explicitly by {@code operationId}; an operation missing from the table fails the
 * spec generation, so a new endpoint can't ship without its errors documented. See ADR-0009 for what
 * 502 and 503 mean.
 */
final class OpenApiErrorResponses {

    static final String PROBLEM_SCHEMA = "Problem";
    static final String PROBLEM_MEDIA_TYPE = "application/problem+json";

    private static final String BAD_REQUEST = "BadRequest";
    private static final String UNAUTHORIZED = "Unauthorized";
    private static final String FORBIDDEN = "Forbidden";
    private static final String NOT_FOUND = "NotFound";
    private static final String CONFLICT = "Conflict";
    private static final String BAD_GATEWAY = "BadGateway";
    private static final String SERVICE_UNAVAILABLE = "ServiceUnavailable";

    private static final Map<String, String> RESPONSE_BY_STATUS = Map.of(
            "400", BAD_REQUEST,
            "401", UNAUTHORIZED,
            "403", FORBIDDEN,
            "404", NOT_FOUND,
            "409", CONFLICT,
            "502", BAD_GATEWAY,
            "503", SERVICE_UNAVAILABLE);

    /** Every operation can fail authentication, be forbidden, or meet an unreachable engine (503). */
    private static final List<String> ALWAYS = List.of("401", "403", "503");

    /** Operations that never call the identity engine beyond authentication, so never answer 502. */
    private static final Set<String> NO_ENGINE_CALL = Set.of("whoAmI", "getTenantConfiguration");

    /** The errors each operation can return on top of {@link #ALWAYS} (and 502 unless listed above). */
    static final Map<String, List<String>> ERRORS_BY_OPERATION = Map.ofEntries(
            // Operator API
            Map.entry("whoAmI", List.of()),
            Map.entry("listTenants", List.of()),
            Map.entry("onboardTenant", List.of("400", "409")),
            Map.entry("getTenant", List.of("400", "404")),
            Map.entry("suspendTenant", List.of("400", "404", "409")),
            Map.entry("activateTenant", List.of("400", "404", "409")),
            Map.entry("rotateTenantCredentials", List.of("400", "404", "409")),
            // Tenant API: configuration and clients
            Map.entry("getTenantConfiguration", List.of()),
            Map.entry("listTenantClients", List.of()),
            Map.entry("createTenantClient", List.of("400", "409")),
            Map.entry("getTenantClient", List.of("400", "404")),
            Map.entry("updateTenantClient", List.of("400", "404")),
            Map.entry("deleteTenantClient", List.of("400", "404")),
            Map.entry("rotateTenantClientSecret", List.of("400", "404", "409")),
            // Tenant API: users
            Map.entry("listTenantUsers", List.of()),
            Map.entry("createTenantUser", List.of("400", "409")),
            Map.entry("getTenantUser", List.of("404")),
            Map.entry("updateTenantUser", List.of("400", "404", "409")),
            Map.entry("deleteTenantUser", List.of("404")),
            Map.entry("setTenantUserTemporaryPassword", List.of("400", "404")),
            // Tenant API: roles
            Map.entry("listTenantRoles", List.of()),
            Map.entry("createTenantRole", List.of("400", "409")),
            Map.entry("getTenantRole", List.of("400", "404")),
            Map.entry("deleteTenantRole", List.of("400", "404")),
            Map.entry("listTenantUserRoles", List.of("404")),
            Map.entry("assignTenantUserRole", List.of("400", "404")),
            Map.entry("unassignTenantUserRole", List.of("400", "404")));

    private OpenApiErrorResponses() {}

    /**
     * Adds the shared {@code Problem} schema and error responses to {@code components}, and references
     * them from every operation of {@code openApi}.
     *
     * @param forbiddenDescription what a 403 means in this API plane
     */
    static void apply(OpenAPI openApi, Components components, String forbiddenDescription) {
        components.addSchemas(PROBLEM_SCHEMA, problemSchema());
        components.addResponses(BAD_REQUEST, problem("Invalid request (`validation-failed`), with the failing fields"));
        components.addResponses(UNAUTHORIZED, problem("Missing or invalid bearer token"));
        components.addResponses(FORBIDDEN, problem(forbiddenDescription));
        components.addResponses(NOT_FOUND, problem("The resource does not exist"));
        components.addResponses(CONFLICT, problem("Conflicts with the current state, for example it already exists"));
        components.addResponses(
                BAD_GATEWAY, problem("The identity engine answered with an error (`identity-backend-error`)"));
        components.addResponses(
                SERVICE_UNAVAILABLE,
                problem("The identity engine is unreachable (`identity-backend-unavailable`); retry later")
                        .addHeaderObject(
                                "Retry-After",
                                new Header()
                                        .description("Seconds to wait before retrying")
                                        .schema(typed("integer"))));

        if (openApi.getPaths() == null) {
            return;
        }
        for (PathItem pathItem : openApi.getPaths().values()) {
            for (Operation operation : pathItem.readOperations()) {
                addErrorResponses(operation);
            }
        }
    }

    private static void addErrorResponses(Operation operation) {
        String operationId = operation.getOperationId();
        List<String> extra = ERRORS_BY_OPERATION.get(operationId);
        if (extra == null) {
            throw new IllegalStateException("No error responses documented for operation '" + operationId
                    + "'; add it to OpenApiErrorResponses.ERRORS_BY_OPERATION");
        }
        Map<String, Boolean> statuses = new LinkedHashMap<>();
        ALWAYS.forEach(status -> statuses.put(status, true));
        extra.forEach(status -> statuses.put(status, true));
        if (!NO_ENGINE_CALL.contains(operationId)) {
            statuses.put("502", true);
        }
        statuses.keySet()
                .forEach(status -> operation
                        .getResponses()
                        .addApiResponse(
                                status,
                                new ApiResponse().$ref("#/components/responses/" + RESPONSE_BY_STATUS.get(status))));
    }

    private static ApiResponse problem(String description) {
        return new ApiResponse()
                .description(description)
                .addHeaderObject(
                        CorrelationIdFilter.HEADER,
                        new Header()
                                .description("This request's correlation id (ADR-0016): yours if you sent a valid "
                                        + "one, otherwise generated. Quote it in support requests")
                                .schema(typed("string")))
                .content(new Content()
                        .addMediaType(
                                PROBLEM_MEDIA_TYPE,
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM_SCHEMA))));
    }

    /** The RFC 9457 body every error carries, plus this API's {@code correlationId} and {@code errors}. */
    @SuppressWarnings("rawtypes")
    private static Schema problemSchema() {
        Schema fieldError =
                typed("object").addProperty("field", typed("string")).addProperty("message", typed("string"));
        return typed("object")
                .description("RFC 9457 problem details")
                .addProperty("type", typed("string").format("uri").description("urn:problem:identity-provider:<code>"))
                .addProperty("title", typed("string"))
                .addProperty("status", typed("integer").format("int32"))
                .addProperty("detail", typed("string"))
                .addProperty("instance", typed("string").format("uri"))
                .addProperty(
                        "correlationId",
                        typed("string").description("Present on 5xx; the same value as the X-Correlation-Id header"))
                .addProperty("errors", typed("array").items(fieldError).description("Present on 400"));
    }

    // OpenAPI 3.1 serializes "types"; 3.0 serializes "type". Setting both keeps the schema valid in either.
    @SuppressWarnings("rawtypes")
    private static Schema typed(String type) {
        return new Schema<>().type(type).types(Set.of(type));
    }
}
