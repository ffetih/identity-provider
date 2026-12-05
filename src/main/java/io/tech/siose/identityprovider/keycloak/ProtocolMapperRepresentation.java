package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record ProtocolMapperRepresentation(
        String id, String name, String protocol, String protocolMapper, Map<String, String> config) {
    ProtocolMapperRepresentation {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}
