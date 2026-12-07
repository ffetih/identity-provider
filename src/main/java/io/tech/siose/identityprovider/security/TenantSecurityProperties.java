package io.tech.siose.identityprovider.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity-provider")
record TenantSecurityProperties(
        @NotBlank String issuerBaseUrl, @NotNull @Valid Keycloak keycloak) {

    /**
     * Keycloak's internal address, for fetching signing keys (JWKS). The timeouts are the same
     * {@code identity-provider.keycloak.*} settings the Admin API client uses (ADR-0009).
     */
    record Keycloak(
            @NotBlank String baseUrl,
            @NotNull @DefaultValue("2s") Duration connectTimeout,
            @NotNull @DefaultValue("30s") Duration readTimeout) {}
}
