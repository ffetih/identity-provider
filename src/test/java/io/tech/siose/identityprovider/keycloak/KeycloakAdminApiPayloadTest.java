package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("KeycloakAdminApi request payloads (I10)")
class KeycloakAdminApiPayloadTest {

    @Test
    @DisplayName("CredentialPayload.toString() never contains the password (I10)")
    void credentialPayloadToStringHidesPassword() {
        KeycloakAdminApi.CredentialPayload credential =
                new KeycloakAdminApi.CredentialPayload("password", "secret-temp-pass", true);

        assertThat(credential.toString()).doesNotContain("secret-temp-pass").contains("value=***");
    }
}
