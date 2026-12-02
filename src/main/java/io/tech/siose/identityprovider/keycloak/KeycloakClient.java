package io.tech.siose.identityprovider.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
record KeycloakClient(
        String id,
        String clientId,
        String protocol,
        boolean enabled,
        boolean publicClient,
        String clientAuthenticatorType,
        boolean serviceAccountsEnabled,
        boolean standardFlowEnabled,
        boolean directAccessGrantsEnabled,
        boolean implicitFlowEnabled) {}
