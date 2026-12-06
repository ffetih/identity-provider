package io.tech.siose.identityprovider.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity-provider")
record TenantSecurityProperties(
        @NotBlank String issuerBaseUrl, @NotNull @Valid Keycloak keycloak) {

    record Keycloak(@NotBlank String baseUrl) {}
}
