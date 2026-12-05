package io.tech.siose.identityprovider.tenant;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity-provider")
record TenantProperties(@NotBlank String issuerBaseUrl) {}
