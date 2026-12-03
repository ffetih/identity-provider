package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakProtocolMapper(
        String id, String name, String protocol, String protocolMapper, Map<String, String> config) {
    KeycloakProtocolMapper {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}
