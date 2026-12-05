package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
record RoleRepresentation(String id, String name) {}
