package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakUser(
    String id,
    String username,
    boolean enabled,
    List<String> requiredActions
) {
    KeycloakUser {
        requiredActions = requiredActions == null ? List.of() : List.copyOf(requiredActions);
    }
}
