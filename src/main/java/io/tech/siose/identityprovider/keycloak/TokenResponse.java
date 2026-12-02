package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonProperty;

record TokenResponse(@JsonProperty("access_token") String accessToken,
                     @JsonProperty("expires_in") long expiresIn) {}
