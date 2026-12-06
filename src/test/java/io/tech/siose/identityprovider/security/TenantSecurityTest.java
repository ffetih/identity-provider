package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.tech.siose.identityprovider.tenant.IdentityBackendException;
import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

/**
 * Fast unit tests of {@link TenantAuthenticationManagerResolver}: JWT claim validation (iss, aud,
 * azp, typ), cheap pre-filter before any {@link TenantStore#find} call, single-lookup behaviour,
 * and PROVISIONING / SUSPENDED handling (ADR-0006).
 */
@DisplayName("Tenant API authentication manager and JWT validator (ADR-0006)")
class TenantSecurityTest {

    private static final String ISSUER_BASE = "https://auth.example.com";
    private static final String ACME_ISSUER = ISSUER_BASE + "/realms/acme";
    private static final Instant CREATED_AT = Instant.parse("2026-12-06T00:00:00Z");

    @Test
    @DisplayName("Tenant JWT validator enforces issuer, audience, azp=tenant-management, and typ=Bearer")
    void tenantJwtValidatorEnforcesAllRequiredClaims() {
        OAuth2TokenValidator<Jwt> validator = TenantAuthenticationManagerResolver.tenantJwtValidator(
                ACME_ISSUER,
                TenantAuthenticationManagerResolver.TENANT_API_AUDIENCE,
                TenantAuthenticationManagerResolver.MANAGEMENT_CLIENT_ID);

        assertThat(validator
                        .validate(jwt(
                                ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", "Bearer"))
                        .hasErrors())
                .isFalse();

        // Wrong issuer
        assertThat(validator
                        .validate(jwt(
                                ISSUER_BASE + "/realms/other",
                                List.of("identity-provider-tenant-api"),
                                "tenant-management",
                                "Bearer"))
                        .hasErrors())
                .isTrue();

        // Missing or wrong audience
        assertThat(validator
                        .validate(jwt(ACME_ISSUER, List.of("account"), "tenant-management", "Bearer"))
                        .hasErrors())
                .isTrue();
        assertThat(validator
                        .validate(jwt(ACME_ISSUER, null, "tenant-management", "Bearer"))
                        .hasErrors())
                .isTrue();

        // Wrong azp
        assertThat(validator
                        .validate(jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "other-client", "Bearer"))
                        .hasErrors())
                .isTrue();

        // ID token (typ=ID) or missing typ is rejected
        assertThat(validator
                        .validate(jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", "ID"))
                        .hasErrors())
                .isTrue();
        assertThat(validator
                        .validate(jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", null))
                        .hasErrors())
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"master", "platform", "admin", "system", "Bad_Id", "ab"})
    @DisplayName("Invalid or reserved tenant path segments are rejected with 401 before any store lookup")
    void rejectsInvalidOrReservedTenantPathWithoutStoreLookup(String badTenant) {
        CountingTenantStore store = new CountingTenantStore();
        TenantAuthenticationManagerResolver resolver = new TenantAuthenticationManagerResolver(
                store,
                ISSUER_BASE,
                id -> token ->
                        jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", "Bearer"));

        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/v1/tenants/" + badTenant + "/configuration");
        assertThatThrownBy(() -> resolver.resolve(request).authenticate(new BearerTokenAuthenticationToken("anything")))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThat(store.findCalls).isZero();
    }

    @Test
    @DisplayName("Cheap pre-filter rejects non-JWT garbage and wrong unverified issuer before touching TenantStore")
    void preFilterRejectsGarbageAndWrongIssuerBeforeStoreLookup() throws Exception {
        CountingTenantStore store = new CountingTenantStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        TenantAuthenticationManagerResolver resolver = new TenantAuthenticationManagerResolver(
                store,
                ISSUER_BASE,
                id -> token ->
                        jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", "Bearer"));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/tenants/acme/configuration");

        assertThatThrownBy(
                        () -> resolver.resolve(request).authenticate(new BearerTokenAuthenticationToken("not-a-jwt")))
                .isInstanceOf(InvalidBearerTokenException.class);

        String wrongIssuerToken = signedJwtWithIssuer(ISSUER_BASE + "/realms/other-tenant");
        assertThatThrownBy(() ->
                        resolver.resolve(request).authenticate(new BearerTokenAuthenticationToken(wrongIssuerToken)))
                .isInstanceOf(InvalidBearerTokenException.class);

        assertThat(store.findCalls).isZero();
    }

    @Test
    @DisplayName(
            "Makes exactly one TenantStore.find per request: grants tenant_management for ACTIVE, tenant_suspended for SUSPENDED, 401 for PROVISIONING")
    void singleLookupHandlesActiveSuspendedAndProvisioning() throws Exception {
        CountingTenantStore store = new CountingTenantStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        store.put(new Tenant(new TenantId("paused"), "Paused Co", TenantStatus.SUSPENDED, CREATED_AT));
        store.put(new Tenant(new TenantId("half"), "Half Done", TenantStatus.PROVISIONING, CREATED_AT));

        TenantAuthenticationManagerResolver resolver = new TenantAuthenticationManagerResolver(
                store,
                ISSUER_BASE,
                id -> token -> jwt(
                        ISSUER_BASE + "/realms/" + id.value(),
                        List.of("identity-provider-tenant-api"),
                        "tenant-management",
                        "Bearer"));

        // ACTIVE -> 1 lookup, ROLE_tenant_management
        Authentication activeAuth = resolver.resolve(
                        new MockHttpServletRequest("GET", "/v1/tenants/acme/configuration"))
                .authenticate(new BearerTokenAuthenticationToken(signedJwtWithIssuer(ACME_ISSUER)));
        assertThat(activeAuth.getAuthorities())
                .extracting(Object::toString)
                .containsExactly(TenantAuthenticationManagerResolver.ROLE_TENANT_MANAGEMENT);
        assertThat(store.findCalls).isEqualTo(1);

        // SUSPENDED -> 1 lookup, ROLE_tenant_suspended (later turned into 403 tenant-suspended)
        store.findCalls = 0;
        Authentication suspendedAuth = resolver.resolve(
                        new MockHttpServletRequest("GET", "/v1/tenants/paused/configuration"))
                .authenticate(new BearerTokenAuthenticationToken(signedJwtWithIssuer(ISSUER_BASE + "/realms/paused")));
        assertThat(suspendedAuth.getAuthorities())
                .extracting(Object::toString)
                .containsExactly(TenantAuthenticationManagerResolver.ROLE_TENANT_SUSPENDED);
        assertThat(store.findCalls).isEqualTo(1);

        // PROVISIONING -> 401 Unauthorized
        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest("GET", "/v1/tenants/half/configuration"))
                        .authenticate(
                                new BearerTokenAuthenticationToken(signedJwtWithIssuer(ISSUER_BASE + "/realms/half"))))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    @DisplayName("An identity engine failure in the tenant lookup is a 503-type failure, not 401 (ADR-0009)")
    void tenantLookupFailureIsBackendFailureNotBadToken() throws Exception {
        CountingTenantStore store = new CountingTenantStore();
        store.failure = new IdentityBackendException("simulated outage") {};
        TenantAuthenticationManagerResolver resolver = new TenantAuthenticationManagerResolver(
                store,
                ISSUER_BASE,
                id -> token ->
                        jwt(ACME_ISSUER, List.of("identity-provider-tenant-api"), "tenant-management", "Bearer"));

        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest("GET", "/v1/tenants/acme/configuration"))
                        .authenticate(new BearerTokenAuthenticationToken(signedJwtWithIssuer(ACME_ISSUER))))
                .isInstanceOf(IdentityBackendAuthenticationException.class)
                .hasCauseInstanceOf(IdentityBackendException.class);
    }

    @Test
    @DisplayName("A JWKS fetch failure is a 503-type failure; a bad token (BadJwtException) stays 401 (ADR-0009)")
    void jwksFailureIsBackendFailureButBadTokenStaysUnauthorized() throws Exception {
        CountingTenantStore store = new CountingTenantStore();
        store.put(new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, CREATED_AT));
        store.put(new Tenant(new TenantId("globex"), "Globex Inc", TenantStatus.ACTIVE, CREATED_AT));
        TenantAuthenticationManagerResolver resolver =
                new TenantAuthenticationManagerResolver(store, ISSUER_BASE, id -> token -> {
                    if (id.value().equals("acme")) {
                        throw new JwtException("Couldn't retrieve remote JWK set: Connection refused");
                    }
                    throw new BadJwtException("Signed JWT rejected: Invalid signature");
                });

        BearerTokenAuthenticationToken acmeToken = new BearerTokenAuthenticationToken(signedJwtWithIssuer(ACME_ISSUER));
        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest("GET", "/v1/tenants/acme/configuration"))
                        .authenticate(acmeToken))
                .isInstanceOf(IdentityBackendAuthenticationException.class);

        BearerTokenAuthenticationToken globexToken =
                new BearerTokenAuthenticationToken(signedJwtWithIssuer(ISSUER_BASE + "/realms/globex"));
        assertThatThrownBy(() -> resolver.resolve(new MockHttpServletRequest("GET", "/v1/tenants/globex/configuration"))
                        .authenticate(globexToken))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    private static Jwt jwt(String issuer, List<String> audience, String azp, String typ) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("service-account-tenant-management")
                .issuer(issuer)
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300));
        if (audience != null) {
            builder.audience(audience);
        }
        if (azp != null) {
            builder.claim("azp", azp);
        }
        if (typ != null) {
            builder.claim("typ", typ);
        }
        return builder.build();
    }

    private static String signedJwtWithIssuer(String issuer) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder().issuer(issuer).build());
        jwt.sign(new MACSigner("0123456789abcdef0123456789abcdef"));
        return jwt.serialize();
    }

    private static final class CountingTenantStore implements TenantStore {

        private final Map<TenantId, Tenant> tenants = new HashMap<>();
        private int findCalls;
        private RuntimeException failure;

        void put(Tenant tenant) {
            tenants.put(tenant.id(), tenant);
        }

        @Override
        public Optional<Tenant> find(TenantId id) {
            findCalls++;
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(tenants.get(id));
        }

        @Override
        public List<Tenant> findAll() {
            return List.copyOf(tenants.values());
        }

        @Override
        public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ManagementCredential configure(TenantId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markReady(TenantId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setEnabled(TenantId id, boolean enabled) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ManagementCredential rotateManagementSecret(TenantId id) {
            throw new UnsupportedOperationException();
        }
    }
}
