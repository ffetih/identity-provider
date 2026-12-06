package io.tech.siose.identityprovider.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class OpenApiConfiguration {

    private static final String API_VERSION = "v1";
    private static final String OPERATOR_BEARER_SCHEME = "operatorBearer";
    private static final String TENANT_BEARER_SCHEME = "tenantBearer";

    @Bean
    OpenAPI openApi() {
        return new OpenAPI().servers(List.of(new Server().url("/")));
    }

    @Bean
    GroupedOpenApi operatorOpenApi() {
        return GroupedOpenApi.builder()
                .group("operator")
                .pathsToMatch("/v1/operator/**")
                .addOpenApiCustomizer(openApi -> configureGroup(
                        openApi,
                        "identity-provider Operator API",
                        "Multi-tenant B2B identity provider facade — Operator Plane.",
                        OPERATOR_BEARER_SCHEME,
                        "Operator JWT issued by the platform identity space.",
                        "The caller is not an operator"))
                .build();
    }

    @Bean
    GroupedOpenApi tenantOpenApi() {
        return GroupedOpenApi.builder()
                .group("tenant")
                .pathsToMatch("/v1/tenants/**")
                .addOpenApiCustomizer(openApi -> configureGroup(
                        openApi,
                        "identity-provider Tenant API",
                        "Multi-tenant B2B identity provider facade — Tenant Management Plane.",
                        TENANT_BEARER_SCHEME,
                        "Tenant management client JWT.",
                        "Forbidden: the tenant is suspended (`tenant-suspended`) or the resource is protected"
                                + " (`protected-client`)"))
                .build();
    }

    private static void configureGroup(
            OpenAPI openApi,
            String title,
            String description,
            String schemeName,
            String schemeDescription,
            String forbiddenDescription) {
        // Assign new Info and Components instances rather than mutating shared objects from the global OpenAPI bean.
        openApi.info(new Info().title(title).version(API_VERSION).description(description));
        Components existing = openApi.getComponents();
        Components components = new Components();
        if (existing != null && existing.getSchemas() != null) {
            // Copy the map: error responses add a schema, and the original may be shared between groups.
            components.schemas(new LinkedHashMap<>(existing.getSchemas()));
        }
        components.addSecuritySchemes(
                schemeName,
                new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(schemeDescription));
        OpenApiErrorResponses.apply(openApi, components, forbiddenDescription);
        openApi.components(components);
        openApi.security(List.of(new SecurityRequirement().addList(schemeName)));
    }
}
