package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.tech.siose.identityprovider.user.Username;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
record UserRepresentation(
        String id,
        String username,
        String email,
        String firstName,
        String lastName,
        boolean enabled,
        List<String> requiredActions) {
    UserRepresentation {
        requiredActions = requiredActions == null ? List.of() : List.copyOf(requiredActions);
    }

    /**
     * True for the user Keycloak creates behind a client with service accounts enabled. Keycloak names
     * it {@code service-account-<clientId>}; the {@code serviceAccountClientId} field is not populated
     * in user responses, so the reserved username prefix is the reliable signal.
     */
    boolean isServiceAccount() {
        return username != null && username.startsWith(Username.RESERVED_PREFIX);
    }
}
