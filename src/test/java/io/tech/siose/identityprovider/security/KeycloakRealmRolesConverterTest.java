package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Unit tests with hand-built {@link Jwt} objects: no Keycloak, no signature, no decoding.
 * Covers the fail-closed role mapping used by the operator security chain (ADR-0003).
 */
@DisplayName("KeycloakRealmRolesConverter: maps Keycloak realm_access.roles to Spring authorities")
class KeycloakRealmRolesConverterTest {

    private final KeycloakRealmRolesConverter converter = new KeycloakRealmRolesConverter();

    @Test
    @DisplayName("Missing or malformed realm_access yields no authorities (fail closed)")
    void returnsEmptyWhenRealmAccessIsMissingOrMalformed() {
        assertThat(converter.convert(jwtBuilder().build())).isEmpty();
        assertThat(converter.convert(
                        jwtBuilder().claim("realm_access", "not-a-map").build()))
                .isEmpty();
        assertThat(converter.convert(jwtBuilder()
                        .claim("realm_access", Map.of("roles", "not-a-list"))
                        .build()))
                .isEmpty();
    }

    @Test
    @DisplayName("Non-string and blank roles are ignored; valid roles get the ROLE_ prefix")
    void ignoresNonStringAndBlankRoles() {
        Jwt jwt = jwtBuilder()
                .claim("realm_access", Map.of("roles", List.of(123, "", "   ", "operator")))
                .build();

        assertThat(converter.convert(jwt))
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_operator");
    }

    private static Jwt.Builder jwtBuilder() {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("user-1")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300));
    }
}
