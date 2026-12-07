package io.tech.siose.identityprovider.keycloak;

import java.util.Objects;
import org.springframework.web.client.RestClient;

public class KeycloakBootstrap {

    static final String MASTER_REALM = "master";
    static final String SERVICE_ACCOUNT_CLIENT_ID = "identity-provider-admin";
    static final String CREATE_REALM_ROLE = "create-realm";
    static final String ADMIN_API_SCOPE = "kc-admin-api";
    static final String PLATFORM_REALM = "platform";
    static final String OPERATOR_ROLE = "operator";
    static final String OPERATOR_CLI_CLIENT_ID = "operator-cli";
    static final String OPERATOR_API_AUDIENCE_MAPPER = "operator-api-audience";
    static final String OPERATOR_API_AUDIENCE = "identity-provider-operator-api";
    static final String FRONTEND_URL_ATTRIBUTE = "frontendUrl";

    private final RestClient restClient;
    private final MasterTokenClient tokenClient;
    private final String platformFrontendUrl;

    public KeycloakBootstrap(RestClient restClient) {
        this(restClient, null);
    }

    /**
     * @param platformFrontendUrl optional base URL (scheme, host, port) the operator uses to reach the
     *     {@code platform} realm when it differs from Keycloak's public hostname (ADR-0013); {@code null}
     *     or blank keeps the global hostname.
     */
    public KeycloakBootstrap(RestClient restClient, String platformFrontendUrl) {
        this.restClient = Objects.requireNonNull(restClient, "restClient must not be null");
        this.tokenClient = new MasterTokenClient(this.restClient);
        this.platformFrontendUrl = normalizeFrontendUrl(platformFrontendUrl);
    }

    public BootstrapResult run(BootstrapCredentials credentials) {
        Objects.requireNonNull(credentials, "credentials must not be null");

        String bootstrapToken;
        try {
            bootstrapToken = tokenClient
                    .passwordToken(credentials.bootstrapUsername(), credentials.bootstrapPassword())
                    .accessToken();
        } catch (KeycloakTokenException bootstrapLoginFailed) {
            if (canServiceAccountAuthenticate(credentials.serviceAccountSecret())) {
                return BootstrapResult.ALREADY_BOOTSTRAPPED;
            }
            throw new KeycloakBootstrapException(
                    "Bootstrap admin sign-in failed and service account could not authenticate: "
                            + bootstrapLoginFailed.getMessage(),
                    bootstrapLoginFailed);
        }

        KeycloakAdminApi admin = new KeycloakAdminApi(restClient, bootstrapToken);

        // Step 2: Ensure the facade's confidential service-account client in master
        admin.ensureServiceAccountClient(MASTER_REALM, SERVICE_ACCOUNT_CLIENT_ID, credentials.serviceAccountSecret());

        // Step 3: Grant least-privilege realm role and Admin API scope
        admin.ensureServiceAccountRealmRole(MASTER_REALM, SERVICE_ACCOUNT_CLIENT_ID, CREATE_REALM_ROLE);
        admin.ensureDefaultClientScope(MASTER_REALM, SERVICE_ACCOUNT_CLIENT_ID, ADMIN_API_SCOPE);

        // Step 4: Ensure platform realm, operator role, and operator user with temporary password
        admin.ensureRealm(PLATFORM_REALM);
        if (platformFrontendUrl != null) {
            admin.ensureRealmAttribute(PLATFORM_REALM, FRONTEND_URL_ATTRIBUTE, platformFrontendUrl);
        }
        admin.ensureRealmRole(PLATFORM_REALM, OPERATOR_ROLE);
        UserRepresentation operator = admin.ensureUserWithTemporaryPassword(
                PLATFORM_REALM, credentials.operatorUsername(), credentials.operatorTemporaryPassword());
        admin.ensureUserRealmRole(PLATFORM_REALM, operator.id(), OPERATOR_ROLE);
        admin.ensureDeviceClient(PLATFORM_REALM, OPERATOR_CLI_CLIENT_ID);
        admin.ensureAudienceMapper(
                PLATFORM_REALM, OPERATOR_CLI_CLIENT_ID, OPERATOR_API_AUDIENCE_MAPPER, OPERATOR_API_AUDIENCE);

        // Step 5: Verify the service account can obtain a token BEFORE deleting the bootstrap admin
        verifyServiceAccountCanAuthenticate(credentials.serviceAccountSecret());

        // Step 6: Only now delete the bootstrap admin from master (invariant I4)
        UserRepresentation bootstrapUser = admin.findUserByUsername(MASTER_REALM, credentials.bootstrapUsername())
                .orElseThrow(() -> new KeycloakBootstrapException(
                        "Bootstrap admin user '" + credentials.bootstrapUsername() + "' not found in master"));
        admin.deleteUser(MASTER_REALM, bootstrapUser.id());

        return BootstrapResult.BOOTSTRAPPED;
    }

    private static String normalizeFrontendUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.strip();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new IllegalArgumentException("platformFrontendUrl must be an absolute http(s) URL");
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private boolean canServiceAccountAuthenticate(String serviceAccountSecret) {
        try {
            tokenClient.clientCredentialsToken(SERVICE_ACCOUNT_CLIENT_ID, serviceAccountSecret);
            return true;
        } catch (KeycloakTokenException e) {
            return false;
        }
    }

    private void verifyServiceAccountCanAuthenticate(String serviceAccountSecret) {
        try {
            tokenClient.clientCredentialsToken(SERVICE_ACCOUNT_CLIENT_ID, serviceAccountSecret);
        } catch (KeycloakTokenException e) {
            throw new KeycloakBootstrapException(
                    "Service account token verification failed; bootstrap admin was not deleted: " + e.getMessage(), e);
        }
    }
}
