package io.tech.siose.identityprovider.tenantapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantQueryService;
import io.tech.siose.identityprovider.tenant.TenantSummary;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
    @Operation(operationId = "getTenantConfiguration")
    TenantConfigurationResponse configuration(@PathVariable String tenantId) {
        TenantSummary summary = queryService.get(new TenantId(tenantId));
        return new TenantConfigurationResponse(
                summary.tenant().id().value(),
                summary.issuer(),
                summary.issuer() + "/.well-known/openid-configuration");
    }

    record TenantConfigurationResponse(String tenantId, String issuer, String discoveryUrl) {}
}
