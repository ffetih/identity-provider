package io.tech.siose.identityprovider.bootstrap;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("bootstrap")
record BootstrapProperties(
        @NotBlank String keycloakUrl,
        @NotBlank String adminUsername,
        @NotBlank String adminPassword,
        @NotBlank String serviceAccountSecret,
        @NotBlank String operatorUsername,
        @NotBlank String operatorTemporaryPassword,
        // Optional: public base URL of the operator's own door to Keycloak (ADR-0013). Unset in Compose.
        String platformFrontendUrl) {

    // Never expose passwords or secrets if properties are logged (invariant I10).
    @Override
    public String toString() {
        return "BootstrapProperties[keycloakUrl="
                + keycloakUrl
                + ", adminUsername="
                + adminUsername
                + ", operatorUsername="
                + operatorUsername
                + ", platformFrontendUrl="
                + platformFrontendUrl
                + "]";
    }
}
