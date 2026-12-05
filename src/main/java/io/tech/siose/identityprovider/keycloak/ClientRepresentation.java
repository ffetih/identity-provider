package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record ClientRepresentation(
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
    ClientRepresentation {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
