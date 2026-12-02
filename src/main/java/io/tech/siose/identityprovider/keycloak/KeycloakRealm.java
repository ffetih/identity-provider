package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakRealm(String id, String realm, boolean enabled) {
}
