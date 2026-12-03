package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakClient(
        String id,
        String clientId,
        String protocol,
        boolean enabled,
        boolean publicClient,
        String clientAuthenticatorType,
        boolean serviceAccountsEnabled,
        boolean standardFlowEnabled,
        boolean directAccessGrantsEnabled,
        boolean implicitFlowEnabled,
        Map<String, String> attributes) {
    KeycloakClient {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
