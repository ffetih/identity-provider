package io.tech.siose.identityprovider.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.tech.siose.identityprovider.keycloak.KeycloakContainers;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup;
import io.tech.siose.identityprovider.keycloak.KeycloakTestSetup.OperatorTestTokens;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end verification of Phase 4 OIDC flows provisioned exclusively through the Operator API
 * and Tenant API (plan §6.2, §4.4, invariant I6, I9): Authorization Code + PKCE sign-in with forced
 * {@code UPDATE_PASSWORD}, Resource Server JWKS validation and cross-tenant rejection (I6), M2M
 * client credentials, and suspend/activate enforcement on the OIDC plane.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("End-user OIDC verification: PKCE, JWKS resource server (I6), M2M, and suspend (Phase 4)")
class EndUserOidcIT {

    private static final String SERVICE_ACCOUNT_SECRET = "it-service-account-secret";
    private static final String SPA_REDIRECT_URI = "http://localhost:3000/callback";
    private static final String SPA_ORIGIN = "http://localhost:3000";
    private static final String PKCE_VERIFIER = "phase4-pkce-verifier-0123456789abcdefghijklmnopqrstuvwxyz";
    private static final Pattern FORM_TAG_PATTERN = Pattern.compile("<form\\b[^>]*>");
    private static final Pattern FORM_ACTION_PATTERN = Pattern.compile("\\baction=\"([^\"]+)\"");
    private static final Pattern THEME_CSS_PATTERN =
            Pattern.compile("href=\"([^\"]+/login/identity-provider/css/login\\.css)\"");
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private static final GenericContainer<?> keycloak = KeycloakContainers.newKeycloak();

    static {
        keycloak.start();
    }

    private OperatorTestTokens operatorTokens;
    private String tenantAIssuer;
    private String tenantADiscoveryUrl;
    private String tenantBIssuer;
    private String billingWorkerSecret;
    private String reportsWorkerSecret;

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("identity-provider.keycloak.base-url", () -> KeycloakContainers.baseUrl(keycloak));
        registry.add("identity-provider.issuer-base-url", () -> KeycloakContainers.baseUrl(keycloak));
        registry.add(
                "identity-provider.operator.issuer", () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform");
        registry.add(
                "identity-provider.operator.jwk-set-uri",
                () -> KeycloakContainers.baseUrl(keycloak) + "/realms/platform/protocol/openid-connect/certs");
        registry.add("IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET", () -> SERVICE_ACCOUNT_SECRET);
    }

    @BeforeAll
    void provisionTenantsThroughPublicApis() throws Exception {
        operatorTokens = KeycloakTestSetup.setupOperatorSecurityTokens(KeycloakContainers.baseUrl(keycloak));
        String opToken = operatorTokens.validOperatorToken();

        // 1. Onboard tenant-a and tenant-b exclusively via Operator API
        Map<String, Object> tenantA = onboardTenant(opToken, "tenant-a", "Acme Corp");
        Map<String, Object> tenantB = onboardTenant(opToken, "tenant-b", "Beta Inc");

        String tenantASecret = managementSecret(tenantA);
        String tenantBSecret = managementSecret(tenantB);
        String tenantAMgmtToken = clientCredentialsToken("tenant-a", "tenant-management", tenantASecret);
        String tenantBMgmtToken = clientCredentialsToken("tenant-b", "tenant-management", tenantBSecret);

        // 2. Fetch OIDC configuration via Tenant API
        Map<String, Object> configA = getTenantConfiguration("tenant-a", tenantAMgmtToken);
        Map<String, Object> configB = getTenantConfiguration("tenant-b", tenantBMgmtToken);
        tenantAIssuer = (String) configA.get("issuer");
        tenantADiscoveryUrl = (String) configA.get("discoveryUrl");
        tenantBIssuer = (String) configB.get("issuer");

        // 3. Provision PUBLIC_PKCE client, SERVICE_M2M client, user (temp password), and RBAC role via Tenant API
        mockMvc.perform(post("/v1/tenants/tenant-a/clients")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "acme-spa",
                                  "displayName": "Acme SPA",
                                  "type": "PUBLIC_PKCE",
                                  "redirectUris": ["http://localhost:3000/callback"],
                                  "postLogoutRedirectUris": ["http://localhost:3000/"]
                                }
                                """))
                .andExpect(status().isCreated());

        String billingJson = mockMvc.perform(post("/v1/tenants/tenant-a/clients")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "billing-worker",
                                  "displayName": "Billing Worker",
                                  "type": "SERVICE_M2M"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        billingWorkerSecret = (String) readJsonMap(billingJson).get("clientSecret");

        String reportsJson = mockMvc.perform(post("/v1/tenants/tenant-a/clients")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clientId": "reports-worker",
                                  "displayName": "Reports Worker",
                                  "type": "SERVICE_M2M"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        reportsWorkerSecret = (String) readJsonMap(reportsJson).get("clientSecret");

        String aliceJson = mockMvc.perform(post("/v1/tenants/tenant-a/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@acme.example",
                                  "firstName": "Alice",
                                  "lastName": "Smith",
                                  "temporaryPassword": "TempUserPass1!"
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String aliceId = (String) readJsonMap(aliceJson).get("id");

        mockMvc.perform(post("/v1/tenants/tenant-a/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "billing:read", "description": "Read billing data"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(put("/v1/tenants/tenant-a/users/{userId}/roles/billing:read", aliceId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantAMgmtToken))
                .andExpect(status().isNoContent());
    }

    @AfterAll
    void stopKeycloak() {
        keycloak.stop();
    }

    @Test
    @DisplayName(
            "Authorization Code + PKCE enforces S256 and UPDATE_PASSWORD; Resource Server accepts own tenant JWT and rejects cross-tenant JWT (I6)")
    void authorizationCodePkceForcedPasswordChangeResourceServerValidationAndI6() throws Exception {
        Map<String, Object> discovery = fetchDiscovery(tenantADiscoveryUrl);
        String authEndpoint = (String) discovery.get("authorization_endpoint");
        String tokenEndpoint = (String) discovery.get("token_endpoint");

        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        Map<String, String> cookies = new LinkedHashMap<>();

        // 1. PKCE-less and plain-PKCE authorization requests to PUBLIC_PKCE client are both rejected (S256 only)
        String noPkceUrl = authEndpoint
                + "?client_id=acme-spa&response_type=code&scope=openid&redirect_uri="
                + urlEncode(SPA_REDIRECT_URI);
        HttpResponse<String> noPkceResp = http.send(
                HttpRequest.newBuilder(URI.create(noPkceUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(noPkceResp.statusCode()).isEqualTo(302);
        assertThat(noPkceResp.headers().firstValue("Location").orElse(""))
                .startsWith(SPA_REDIRECT_URI)
                .contains("error=invalid_request");

        String plainPkceUrl =
                noPkceUrl + "&code_challenge=" + urlEncode(PKCE_VERIFIER) + "&code_challenge_method=plain";
        HttpResponse<String> plainPkceResp = http.send(
                HttpRequest.newBuilder(URI.create(plainPkceUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(plainPkceResp.statusCode()).isEqualTo(302);
        assertThat(plainPkceResp.headers().firstValue("Location").orElse(""))
                .startsWith(SPA_REDIRECT_URI)
                .contains("error=invalid_request");

        // 2. Authorization Code + PKCE (S256): load custom themed login page (tenant displayName, no Keycloak branding)
        String authUrl = authEndpoint
                + "?client_id=acme-spa&response_type=code&scope=openid&redirect_uri="
                + urlEncode(SPA_REDIRECT_URI)
                + "&code_challenge="
                + s256Challenge(PKCE_VERIFIER)
                + "&code_challenge_method=S256";
        HttpResponse<String> loginPage = http.send(
                HttpRequest.newBuilder(URI.create(authUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(loginPage.statusCode()).isEqualTo(200);
        assertThat(loginPage.body()).contains("Acme Corp");
        assertThat(loginPage.body().toLowerCase(Locale.ROOT)).doesNotContain("keycloak");
        // The base login form renders the show-password button and its script; the theme shows the
        // button's aria-label as text, which the script switches between show and hide.
        assertThat(loginPage.body())
                .contains("data-password-toggle")
                .contains("aria-label=\"Show password\"")
                .contains("passwordVisibility.js");
        String themeCssHref = extractThemeCssHref(loginPage.body());
        URI themeCssUri = URI.create(KeycloakContainers.baseUrl(keycloak)).resolve(themeCssHref);
        HttpResponse<String> themeCss =
                http.send(HttpRequest.newBuilder(themeCssUri).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(themeCss.statusCode()).isEqualTo(200);
        assertThat(themeCss.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains("text/css");
        assertThat(themeCss.body().toLowerCase(Locale.ROOT)).doesNotContain("keycloak");
        assertThat(themeCss.body()).contains("content: attr(aria-label)");
        captureCookies(loginPage, cookies);

        // 3. Submit temporary password -> Keycloak redirects to forced UPDATE_PASSWORD required action (plan §4.4)
        String loginAction = extractFormAction(loginPage.body(), "kc-form-login");
        HttpResponse<String> loginSubmit =
                postForm(http, loginAction, Map.of("username", "alice", "password", "TempUserPass1!"), cookies);
        assertThat(loginSubmit.statusCode())
                .as("Login POST failed (action=%s): %s", loginAction, loginSubmit.body())
                .isEqualTo(302);
        captureCookies(loginSubmit, cookies);
        String requiredActionUrl = loginSubmit.headers().firstValue("Location").orElseThrow();
        assertThat(requiredActionUrl).contains("required-action");

        HttpResponse<String> updatePasswordPage = getWithCookies(http, requiredActionUrl, cookies);
        assertThat(updatePasswordPage.statusCode())
                .as("UPDATE_PASSWORD GET failed (url=%s): %s", requiredActionUrl, updatePasswordPage.body())
                .isEqualTo(200);
        assertThat(updatePasswordPage.body()).contains("password-new").contains("password-confirm");
        captureCookies(updatePasswordPage, cookies);

        // 4. Set permanent password -> redirects to redirect_uri with authorization code
        String updateAction = extractFormAction(updatePasswordPage.body(), "kc-passwd-update-form");
        HttpResponse<String> callbackRedirect = postForm(
                http,
                updateAction,
                Map.of("password-new", "PermanentPass2!", "password-confirm", "PermanentPass2!"),
                cookies);
        assertThat(callbackRedirect.statusCode())
                .as("Update password POST failed (action=%s): %s", updateAction, callbackRedirect.body())
                .isEqualTo(302);
        captureCookies(callbackRedirect, cookies);
        String location = callbackRedirect.headers().firstValue("Location").orElseThrow();
        assertThat(location).startsWith(SPA_REDIRECT_URI);
        String authCode = extractQueryParam(location, "code");
        assertThat(authCode).isNotBlank();

        // 5. Exchange code + code_verifier at token endpoint, as a browser app does: cross-origin, with an
        // Origin header. Keycloak must answer with CORS headers for the redirect URI's origin (Web Origins "+").
        HttpResponse<String> tokenResponse = postForm(
                http,
                tokenEndpoint,
                Map.of(
                        "grant_type", "authorization_code",
                        "client_id", "acme-spa",
                        "redirect_uri", SPA_REDIRECT_URI,
                        "code", authCode,
                        "code_verifier", PKCE_VERIFIER),
                Map.of(),
                Map.of("Origin", SPA_ORIGIN));
        assertThat(tokenResponse.statusCode()).isEqualTo(200);
        assertThat(tokenResponse.headers().firstValue("Access-Control-Allow-Origin"))
                .contains(SPA_ORIGIN);
        Map<String, Object> tokens = readJsonMap(tokenResponse.body());
        String endUserAccessToken = (String) tokens.get("access_token");
        String endUserIdToken = (String) tokens.get("id_token");
        assertThat(endUserAccessToken).isNotBlank();
        assertThat(endUserIdToken).isNotBlank();

        // 6. Resource Server JWKS validation via OIDC discovery + I6 cross-tenant rejection
        JwtDecoder tenantAResourceServer = JwtDecoders.fromOidcIssuerLocation(tenantAIssuer);
        JwtDecoder tenantBResourceServer = JwtDecoders.fromOidcIssuerLocation(tenantBIssuer);

        Jwt validatedByA = tenantAResourceServer.decode(endUserAccessToken);
        assertThat(validatedByA.getIssuer().toString()).isEqualTo(tenantAIssuer);
        assertThat(validatedByA.getClaimAsString("preferred_username")).isEqualTo("alice");
        assertThat(realmRoles(validatedByA)).contains("billing:read");

        // Invariant I6: tenant A's token MUST be rejected by tenant B's resource server
        assertThatThrownBy(() -> tenantBResourceServer.decode(endUserAccessToken))
                .isInstanceOf(JwtException.class);

        // End-user token is also refused by tenant A's own management API (ADR-0006)
        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + endUserAccessToken))
                .andExpect(status().isUnauthorized());

        // 7. RP-initiated logout (#95): only a registered postLogoutRedirectUri is honoured.
        // id_token_hint lets Keycloak skip its "Do you want to log out?" confirmation page.
        String endSessionEndpoint = (String) discovery.get("end_session_endpoint");
        String unregisteredLogout = endSessionEndpoint + "?id_token_hint=" + urlEncode(endUserIdToken)
                + "&post_logout_redirect_uri=" + urlEncode("http://localhost:3000/elsewhere");
        HttpResponse<String> refusedLogout = getWithCookies(http, unregisteredLogout, cookies);
        assertThat(refusedLogout.statusCode()).isEqualTo(400);
        assertThat(refusedLogout.body().toLowerCase(Locale.ROOT)).doesNotContain("keycloak");

        String registeredLogout = endSessionEndpoint + "?id_token_hint=" + urlEncode(endUserIdToken)
                + "&post_logout_redirect_uri=" + urlEncode("http://localhost:3000/");
        HttpResponse<String> logout = getWithCookies(http, registeredLogout, cookies);
        assertThat(logout.statusCode())
                .as("Logout failed (url=%s): %s", registeredLogout, logout.body())
                .isEqualTo(302);
        assertThat(logout.headers().firstValue("Location").orElse("")).startsWith("http://localhost:3000/");
    }

    @Test
    @DisplayName(
            "M2M client_credentials token is accepted by own resource server, rejected by tenant-b (I6), and refused by Tenant API")
    void m2mClientCredentialsFlowValidatedByResourceServerAndRejectedCrossTenant() throws Exception {
        String m2mToken = clientCredentialsToken("tenant-a", "billing-worker", billingWorkerSecret);

        JwtDecoder tenantAResourceServer = JwtDecoders.fromOidcIssuerLocation(tenantAIssuer);
        JwtDecoder tenantBResourceServer = JwtDecoders.fromOidcIssuerLocation(tenantBIssuer);

        Jwt decoded = tenantAResourceServer.decode(m2mToken);
        assertThat(decoded.getIssuer().toString()).isEqualTo(tenantAIssuer);
        assertThat(decoded.getClaimAsString("azp")).isEqualTo("billing-worker");

        // Invariant I6
        assertThatThrownBy(() -> tenantBResourceServer.decode(m2mToken)).isInstanceOf(JwtException.class);

        // Not tenant-management -> refused by Tenant Management API
        mockMvc.perform(get("/v1/tenants/tenant-a/configuration")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + m2mToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Resource Server restricts intra-tenant callers via azp allowlist (ADR-0011)")
    void resourceServerCanRestrictIntraTenantCallersByAzp() {
        String billingToken = clientCredentialsToken("tenant-a", "billing-worker", billingWorkerSecret);
        String reportsToken = clientCredentialsToken("tenant-a", "reports-worker", reportsWorkerSecret);

        NimbusJwtDecoder billingApiDecoder =
                NimbusJwtDecoder.withIssuerLocation(tenantAIssuer).build();
        billingApiDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(tenantAIssuer),
                new JwtClaimValidator<String>("azp", "billing-worker"::equals)));

        Jwt accepted = billingApiDecoder.decode(billingToken);
        assertThat(accepted.getClaimAsString("azp")).isEqualTo("billing-worker");

        // Same tenant (tenant-a), valid signature & issuer, but different calling client -> rejected
        assertThatThrownBy(() -> billingApiDecoder.decode(reportsToken)).isInstanceOf(JwtValidationException.class);
    }

    @Test
    @DisplayName(
            "Suspending tenant-a via Operator API blocks end-user OIDC sign-in and M2M tokens; activate restores both (I9)")
    void suspendBlocksEndUserOidcSignInAndM2mTokensAndActivateRestoresBoth() throws Exception {
        Map<String, Object> discovery = fetchDiscovery(tenantADiscoveryUrl);
        String authEndpoint = (String) discovery.get("authorization_endpoint");
        String authUrl = authEndpoint
                + "?client_id=acme-spa&response_type=code&scope=openid&redirect_uri="
                + urlEncode(SPA_REDIRECT_URI)
                + "&code_challenge="
                + s256Challenge(PKCE_VERIFIER)
                + "&code_challenge_method=S256";
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        // Issue an M2M token before suspend to pin the documented stateless-JWT window (ADR-0004)
        String preSuspendToken = clientCredentialsToken("tenant-a", "billing-worker", billingWorkerSecret);
        JwtDecoder tenantAResourceServer = JwtDecoders.fromOidcIssuerLocation(tenantAIssuer);

        mockMvc.perform(post("/v1/operator/tenants/tenant-a/suspend")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorTokens.validOperatorToken()))
                .andExpect(status().isOk());

        try {
            // Existing unexpired access token still validates against the resource server until its 300 s TTL
            assertThat(tenantAResourceServer.decode(preSuspendToken).getClaimAsString("azp"))
                    .isEqualTo("billing-worker");

            HttpResponse<String> suspendedLogin = http.send(
                    HttpRequest.newBuilder(URI.create(authUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(suspendedLogin.statusCode()).isEqualTo(400);
            assertThat(suspendedLogin.body().toLowerCase(Locale.ROOT)).doesNotContain("keycloak");

            assertThatThrownBy(() -> clientCredentialsToken("tenant-a", "billing-worker", billingWorkerSecret))
                    .isInstanceOf(HttpClientErrorException.Forbidden.class)
                    .hasMessageContaining("Realm not enabled");
        } finally {
            mockMvc.perform(post("/v1/operator/tenants/tenant-a/activate")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorTokens.validOperatorToken()))
                    .andExpect(status().isOk());
        }

        HttpResponse<String> restoredLogin = http.send(
                HttpRequest.newBuilder(URI.create(authUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(restoredLogin.statusCode()).isEqualTo(200);
        assertThat(clientCredentialsToken("tenant-a", "billing-worker", billingWorkerSecret))
                .isNotBlank();
    }

    private Map<String, Object> onboardTenant(String operatorToken, String tenantId, String displayName)
            throws Exception {
        String json = mockMvc.perform(post("/v1/operator/tenants")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenantId\":\"" + tenantId + "\",\"displayName\":\"" + displayName + "\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return readJsonMap(json);
    }

    private Map<String, Object> getTenantConfiguration(String tenantId, String tenantMgmtToken) throws Exception {
        String json = mockMvc.perform(get("/v1/tenants/{tenantId}/configuration", tenantId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantMgmtToken))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return readJsonMap(json);
    }

    @SuppressWarnings("unchecked")
    private static String managementSecret(Map<String, Object> onboardResponse) {
        Map<String, Object> client = (Map<String, Object>) onboardResponse.get("managementClient");
        return (String) client.get("clientSecret");
    }

    private static String clientCredentialsToken(String realm, String clientId, String clientSecret) {
        RestClient client = RestClient.create(KeycloakContainers.baseUrl(keycloak));
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);

        String body = client.post()
                .uri("/realms/{realm}/protocol/openid-connect/token", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(String.class);
        return (String) readJsonMap(body).get("access_token");
    }

    private static Map<String, Object> fetchDiscovery(String discoveryUrl) {
        String body = RestClient.create().get().uri(discoveryUrl).retrieve().body(String.class);
        return readJsonMap(body);
    }

    private static HttpResponse<String> getWithCookies(HttpClient http, String url, Map<String, String> cookies)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).GET();
        if (!cookies.isEmpty()) {
            String cookieHeader = cookies.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; "));
            builder.header(HttpHeaders.COOKIE, cookieHeader);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postForm(
            HttpClient http, String url, Map<String, String> params, Map<String, String> cookies) throws Exception {
        return postForm(http, url, params, cookies, Map.of());
    }

    private static HttpResponse<String> postForm(
            HttpClient http,
            String url,
            Map<String, String> params,
            Map<String, String> cookies,
            Map<String, String> headers)
            throws Exception {
        StringBuilder form = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(form.toString()));
        if (!cookies.isEmpty()) {
            String cookieHeader = cookies.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; "));
            builder.header(HttpHeaders.COOKIE, cookieHeader);
        }
        headers.forEach(builder::header);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void captureCookies(HttpResponse<?> response, Map<String, String> cookies) {
        for (String setCookie : response.headers().allValues("Set-Cookie")) {
            String nameValue = setCookie.split(";", 2)[0].trim();
            int eq = nameValue.indexOf('=');
            if (eq > 0) {
                String name = nameValue.substring(0, eq).trim();
                String value = nameValue.substring(eq + 1).trim();
                if (value.isEmpty() || setCookie.contains("Max-Age=0")) {
                    cookies.remove(name);
                } else {
                    cookies.put(name, value);
                }
            }
        }
    }

    private static String extractThemeCssHref(String html) {
        Matcher matcher = THEME_CSS_PATTERN.matcher(html);
        assertThat(matcher.find())
                .as("Expected identity-provider theme stylesheet link in login page HTML")
                .isTrue();
        return matcher.group(1);
    }

    private static String extractFormAction(String html, String formId) {
        String idAttr = "id=\"" + formId + "\"";
        Matcher formMatcher = FORM_TAG_PATTERN.matcher(html);
        while (formMatcher.find()) {
            String formTag = formMatcher.group();
            if (formTag.contains(idAttr)) {
                Matcher actionMatcher = FORM_ACTION_PATTERN.matcher(formTag);
                assertThat(actionMatcher.find())
                        .as("Expected action attribute on form id='%s'", formId)
                        .isTrue();
                return actionMatcher.group(1).replace("&amp;", "&");
            }
        }
        throw new AssertionError("Expected <form id=\"" + formId + "\"> in Keycloak page");
    }

    private static String extractQueryParam(String url, String name) {
        String query = URI.create(url).getRawQuery();
        assertThat(query).isNotBlank();
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && name.equals(kv[0])) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing query param '" + name + "' in " + url);
    }

    private static String s256Challenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static Collection<String> realmRoles(Jwt jwt) {
        Map<String, Object> realmAccess = jwt.getClaim("realm_access");
        assertThat(realmAccess).isNotNull();
        return (Collection<String>) realmAccess.get("roles");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readJsonMap(String json) {
        return JSON_MAPPER.readValue(json, Map.class);
    }
}
