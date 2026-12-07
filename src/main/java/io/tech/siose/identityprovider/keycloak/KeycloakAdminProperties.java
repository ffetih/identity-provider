package io.tech.siose.identityprovider.keycloak;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Where and how the facade reaches Keycloak's Admin API and token endpoint.
 *
 * @param connectTimeout how long to wait for a connection (ADR-0009); fail fast to {@code 503}
 * @param readTimeout how long to wait for an answer once connected
 */
@Validated
@ConfigurationProperties("identity-provider.keycloak")
record KeycloakAdminProperties(
        @NotBlank String baseUrl,
        @NotNull @DefaultValue("2s") Duration connectTimeout,
        @NotNull @DefaultValue("30s") Duration readTimeout) {}
