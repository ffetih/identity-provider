package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record ClientRepresentation(
        String id,
        String clientId,
        String name,
        String protocol,
        boolean enabled,
        boolean publicClient,
        String clientAuthenticatorType,
        boolean serviceAccountsEnabled,
        boolean standardFlowEnabled,
        boolean directAccessGrantsEnabled,
        boolean implicitFlowEnabled,
        List<String> redirectUris,
        List<String> webOrigins,
        Map<String, String> attributes) {
    ClientRepresentation {
        redirectUris = redirectUris == null ? List.of() : List.copyOf(redirectUris);
        webOrigins = webOrigins == null ? List.of() : List.copyOf(webOrigins);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
