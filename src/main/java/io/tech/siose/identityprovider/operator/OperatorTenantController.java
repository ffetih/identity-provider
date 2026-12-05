package io.tech.siose.identityprovider.operator;

import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.OnboardingResult;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import io.tech.siose.identityprovider.tenant.TenantQueryService;
import io.tech.siose.identityprovider.tenant.TenantSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/operator/tenants")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class OperatorTenantController {

    private static final Logger log = LoggerFactory.getLogger(OperatorTenantController.class);

    private final TenantOnboardingService onboardingService;
    private final TenantQueryService queryService;

    OperatorTenantController(TenantOnboardingService onboardingService, TenantQueryService queryService) {
        this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService must not be null");
        this.queryService = Objects.requireNonNull(queryService, "queryService must not be null");
    }

    @PostMapping
    ResponseEntity<OnboardTenantResponse> onboard(@Valid @RequestBody OnboardTenantRequest request) {
        OnboardingResult result = onboardingService.onboard(new TenantId(request.tenantId()), request.displayName());
        Tenant tenant = result.tenant();
        ManagementCredential credential = result.credential();

        log.info("Onboarded tenant '{}' (status={})", tenant.id().value(), tenant.status());

        OnboardTenantResponse body = new OnboardTenantResponse(
                tenant.id().value(),
                tenant.displayName(),
                tenant.status().name(),
                tenant.createdAt(),
                result.issuer(),
                new ManagementClientDto(credential.clientId(), credential.clientSecret()));

        URI location = URI.create("/v1/operator/tenants/" + tenant.id().value());
        return ResponseEntity.created(location).body(body);
    }

    @GetMapping
    TenantListResponse list() {
        List<TenantResponse> tenants = queryService.list().stream()
                .map(OperatorTenantController::toTenantResponse)
                .toList();
        return new TenantListResponse(tenants);
    }

    @GetMapping("/{tenantId}")
    TenantResponse get(@PathVariable String tenantId) {
        return toTenantResponse(queryService.get(new TenantId(tenantId)));
    }

    private static TenantResponse toTenantResponse(TenantSummary summary) {
        Tenant tenant = summary.tenant();
        return new TenantResponse(
                tenant.id().value(),
                tenant.displayName(),
                tenant.status().name(),
                tenant.createdAt(),
                summary.issuer());
    }

    record OnboardTenantRequest(
            @NotBlank(message = "must not be blank") String tenantId,
            @NotBlank(message = "must not be blank") String displayName) {}

    record OnboardTenantResponse(
            String tenantId,
            String displayName,
            String status,
            Instant createdAt,
            String issuer,
            ManagementClientDto managementClient) {}

    record ManagementClientDto(String clientId, String clientSecret) {}

    record TenantResponse(String tenantId, String displayName, String status, Instant createdAt, String issuer) {}

    record TenantListResponse(List<TenantResponse> tenants) {}
}
