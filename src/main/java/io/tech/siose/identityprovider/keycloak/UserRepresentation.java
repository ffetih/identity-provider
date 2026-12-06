package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
record UserRepresentation(
        String id,
        String username,
        String email,
        String firstName,
        String lastName,
        boolean enabled,
        List<String> requiredActions,
        String serviceAccountClientId) {
    UserRepresentation {
        requiredActions = requiredActions == null ? List.of() : List.copyOf(requiredActions);
    }

    /** True for the user Keycloak creates behind a client with service accounts enabled. */
    boolean isServiceAccount() {
        return serviceAccountClientId != null;
    }
}
