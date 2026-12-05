package io.tech.siose.identityprovider.operator;

import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.OnboardingResult;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantOnboardingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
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

    OperatorTenantController(TenantOnboardingService onboardingService) {
        this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService must not be null");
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
}
