package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakRealm(String id, String realm, boolean enabled, Map<String, String> attributes) {
    KeycloakRealm {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
