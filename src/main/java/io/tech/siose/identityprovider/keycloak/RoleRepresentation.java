package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/**
 * A Keycloak realm role. {@code description} and {@code attributes} are only present in full
 * representations; role-mapping endpoints return roles without them.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_EMPTY)
record RoleRepresentation(String id, String name, String description, Map<String, List<String>> attributes) {

    RoleRepresentation {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    boolean hasAttribute(String key, String value) {
        return attributes.getOrDefault(key, List.of()).contains(value);
    }
}
