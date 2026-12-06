package io.tech.siose.identityprovider.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class OpenApiConfiguration {

    private static final String OPERATOR_BEARER_SCHEME = "operatorBearer";

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("identity-provider Operator API")
                        .version("v1")
                        .description("Multi-tenant B2B identity provider facade — Operator Plane."))
                .servers(List.of(new Server().url("/")))
                .components(new Components()
                        .addSecuritySchemes(
                                OPERATOR_BEARER_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("Operator JWT issued by the platform identity space.")))
                .addSecurityItem(new SecurityRequirement().addList(OPERATOR_BEARER_SCHEME));
    }

    @Bean
    GroupedOpenApi operatorOpenApi() {
        return GroupedOpenApi.builder()
                .group("operator")
                .pathsToMatch("/v1/operator/**")
                .build();
    }

    @Bean
    GroupedOpenApi tenantOpenApi() {
        return GroupedOpenApi.builder()
                .group("tenant")
                .pathsToMatch("/v1/tenants/**")
                .addOpenApiCustomizer(openApi -> {
                    openApi.getInfo()
                            .title("identity-provider Tenant API")
                            .description("Multi-tenant B2B identity provider facade — Tenant Management Plane.");
                    openApi.getComponents().getSecuritySchemes().clear();
                    openApi.getComponents()
                            .addSecuritySchemes(
                                    "tenantBearer",
                                    new SecurityScheme()
                                            .type(SecurityScheme.Type.HTTP)
                                            .scheme("bearer")
                                            .bearerFormat("JWT")
                                            .description("Tenant management client JWT."));
                    openApi.setSecurity(List.of(new SecurityRequirement().addList("tenantBearer")));
                })
                .build();
    }
}
