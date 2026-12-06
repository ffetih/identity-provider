package io.tech.siose.identityprovider.tenantapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.security.AuthenticatedTenant;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantQueryService;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@RequestMapping("/v1/tenants/{tenantId}")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantConfigurationController {

    private final TenantQueryService queryService;

    TenantConfigurationController(TenantQueryService queryService) {
        this.queryService = Objects.requireNonNull(queryService, "queryService must not be null");
    }

    @GetMapping("/configuration")
    @Operation(
            operationId = "getTenantConfiguration",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    TenantConfigurationResponse configuration(@AuthenticatedTenant Tenant tenant) {
        String issuer = queryService.issuerFor(tenant.id());
        return new TenantConfigurationResponse(
                tenant.id().value(), issuer, issuer + "/.well-known/openid-configuration");
    }

    record TenantConfigurationResponse(String tenantId, String issuer, String discoveryUrl) {}
}
