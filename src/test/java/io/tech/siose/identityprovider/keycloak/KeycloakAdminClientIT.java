package io.tech.siose.identityprovider.keycloak;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class KeycloakAdminClientIT {

    @Container
    static GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    private RestClient restClient() {
        return RestClient.create(KeycloakContainers.baseUrl(keycloak));
    }

    private KeycloakAdminClient adminClient(RestClient restClient) {
        String token = new MasterTokenClient(restClient)
            .passwordToken(KeycloakContainers.BOOTSTRAP_USERNAME, KeycloakContainers.BOOTSTRAP_PASSWORD)
            .accessToken();
        return new KeycloakAdminClient(restClient, token);
    }

    @Test
    void ensuresServiceAccountClientAndIsIdempotent() {
        RestClient restClient = restClient();
        KeycloakAdminClient admin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String secret = "bootstrap-service-account-secret-1";

        KeycloakClient first = admin.ensureServiceAccountClient("master", "identity-provider-admin", secret);

        assertThat(first.id()).isNotBlank();
        assertThat(first.clientId()).isEqualTo("identity-provider-admin");
        assertThat(first.protocol()).isEqualTo("openid-connect");
        assertThat(first.enabled()).isTrue();
        assertThat(first.publicClient()).isFalse();
        assertThat(first.clientAuthenticatorType()).isEqualTo("client-secret");
        assertThat(first.serviceAccountsEnabled()).isTrue();
        assertThat(first.standardFlowEnabled()).isFalse();
        assertThat(first.directAccessGrantsEnabled()).isFalse();
        assertThat(first.implicitFlowEnabled()).isFalse();

        TokenResponse token = tokenClient.clientCredentialsToken("identity-provider-admin", secret);
        assertThat(token.accessToken().split("\\.")).hasSize(3);

        KeycloakClient second = admin.ensureServiceAccountClient("master", "identity-provider-admin", secret);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void updatesExistingClientSecretInPlace() {
        RestClient restClient = restClient();
        KeycloakAdminClient admin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-rotate";
        String oldSecret = "old-service-account-secret";
        String newSecret = "new-service-account-secret";

        KeycloakClient initial = admin.ensureServiceAccountClient("master", clientId, oldSecret);
        KeycloakClient updated = admin.ensureServiceAccountClient("master", clientId, newSecret);

        assertThat(updated.id()).isEqualTo(initial.id());
        assertThat(tokenClient.clientCredentialsToken(clientId, newSecret).accessToken()).isNotBlank();
        assertThatThrownBy(() -> tokenClient.clientCredentialsToken(clientId, oldSecret))
            .isInstanceOf(KeycloakTokenException.class)
            .hasMessageNotContaining(oldSecret);
    }

    @Test
    void grantsCreateRealmAsLeastPrivilegeRole() {
        RestClient restClient = restClient();
        KeycloakAdminClient bootstrapAdmin = adminClient(restClient);
        MasterTokenClient tokenClient = new MasterTokenClient(restClient);
        String clientId = "identity-provider-admin-role-test";
        String secret = "service-account-role-secret";

        bootstrapAdmin.ensureServiceAccountClient("master", clientId, secret);

        // Idempotent: granting the same role twice succeeds with no duplicate
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");
        bootstrapAdmin.ensureServiceAccountRealmRole("master", clientId, "create-realm");

        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");
        bootstrapAdmin.ensureDefaultClientScope("master", clientId, "kc-admin-api");

        assertThat(bootstrapAdmin.serviceAccountRealmRoles("master", clientId))
            .extracting(KeycloakRole::name)
            .contains("create-realm")
            .doesNotContain("admin");

        KeycloakAdminClient serviceAccountAdmin = new KeycloakAdminClient(
            restClient,
            () -> tokenClient.clientCredentialsToken(clientId, secret).accessToken()
        );

        // Can create a realm and administer it
        serviceAccountAdmin.createRealm("tenant-alpha");
        KeycloakClient tenantClient = serviceAccountAdmin.ensureServiceAccountClient(
            "tenant-alpha",
            "tenant-mgmt",
            "tenant-mgmt-secret"
        );
        assertThat(tenantClient.clientId()).isEqualTo("tenant-mgmt");
        assertThat(tenantClient.serviceAccountsEnabled()).isTrue();

        // Cannot read or manage master
        assertThatThrownBy(() -> serviceAccountAdmin.findClient("master", clientId))
            .isInstanceOf(KeycloakAdminException.class)
            .hasMessageContaining("HTTP 403");

        assertThatThrownBy(() -> serviceAccountAdmin.ensureServiceAccountRealmRole("master", clientId, "admin"))
            .isInstanceOf(KeycloakAdminException.class)
            .hasMessageContaining("HTTP 403");

        // Cannot manage a realm created by someone else (e.g. platform realm created by bootstrap)
        bootstrapAdmin.createRealm("other-realm");
        assertThatThrownBy(() -> serviceAccountAdmin.ensureServiceAccountClient(
            "other-realm",
            "forbidden-client",
            "forbidden-secret"
        ))
            .isInstanceOf(KeycloakAdminException.class)
            .hasMessageContaining("HTTP 403")
            .hasMessageNotContaining("forbidden-secret");
    }
}
