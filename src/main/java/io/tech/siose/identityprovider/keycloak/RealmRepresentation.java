package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
record RealmRepresentation(
        String id,
        String realm,
        String displayName,
        boolean enabled,
        boolean bruteForceProtected,
        int accessTokenLifespan,
        String loginTheme,
        Map<String, String> attributes) {
    RealmRepresentation {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
