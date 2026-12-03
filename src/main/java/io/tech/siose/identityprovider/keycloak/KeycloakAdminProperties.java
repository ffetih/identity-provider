package io.tech.siose.identityprovider.keycloak;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity-provider.keycloak")
record KeycloakAdminProperties(@NotBlank String baseUrl) {}
