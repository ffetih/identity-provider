package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class OperatorSecurityTest {

    private final KeycloakRealmRolesConverter rolesConverter = new KeycloakRealmRolesConverter();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void operatorEndpointWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami")).andExpect(status().isUnauthorized());
    }

    @Test
    void operatorEndpointWithoutOperatorRoleReturns403() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami")
                        .with(jwt().jwt(token -> token.subject("user-1")
                                        .claim("realm_access", Map.of("roles", List.of("viewer"))))
                                .authorities(rolesConverter)))
                .andExpect(status().isForbidden());
    }

    @Test
    void operatorEndpointWithOperatorRoleReturns200AndSubjectAndRoles() throws Exception {
        mockMvc.perform(get("/v1/operator/whoami")
                        .with(jwt().jwt(token -> token.subject("operator-1")
                                        .claim("realm_access", Map.of("roles", List.of("operator", "auditor"))))
                                .authorities(rolesConverter)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subject").value("operator-1"))
                .andExpect(jsonPath("$.roles[0]").value("auditor"))
                .andExpect(jsonPath("$.roles[1]").value("operator"));
    }

    @Test
    void actuatorHealthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void unmatchedPathIsDeniedWithoutToken() throws Exception {
        mockMvc.perform(get("/v1/other")).andExpect(status().isForbidden());
    }

    @Test
    void unmatchedPathIsDeniedEvenWithOperatorRole() throws Exception {
        mockMvc.perform(get("/v1/other")
                        .with(jwt().jwt(token -> token.subject("operator-1")
                                        .claim("realm_access", Map.of("roles", List.of("operator"))))
                                .authorities(rolesConverter)))
                .andExpect(status().isForbidden());
    }

    @Test
    void operatorJwtValidatorEnforcesIssuerAndAudience() {
        String issuer = "http://localhost:8180/realms/platform";
        String audience = "identity-provider-operator-api";
        OAuth2TokenValidator<Jwt> validator = SecurityConfiguration.operatorJwtValidator(issuer, audience);

        Jwt valid = jwtWith(issuer, List.of(audience));
        assertThat(validator.validate(valid).hasErrors()).isFalse();

        Jwt wrongIssuer = jwtWith("http://localhost:8180/realms/master", List.of(audience));
        assertThat(validator.validate(wrongIssuer).hasErrors()).isTrue();

        Jwt wrongAudience = jwtWith(issuer, List.of("account"));
        assertThat(validator.validate(wrongAudience).hasErrors()).isTrue();

        Jwt missingAudience = jwtWith(issuer, null);
        assertThat(validator.validate(missingAudience).hasErrors()).isTrue();
    }

    private static Jwt jwtWith(String issuer, List<String> audience) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("operator-1")
                .issuer(issuer)
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300));
        if (audience != null) {
            builder.audience(audience);
        }
        return builder.build();
    }
}
