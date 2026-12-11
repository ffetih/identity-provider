package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of the Bearer challenge clean-up: {@code resource_metadata} points at a document the
 * facade doesn't publish, behind a path the public door doesn't route (ADR-0013, drill D2).
 */
@DisplayName("Bearer challenges carry no resource_metadata (ADR-0013)")
class ProblemDetailSecurityHandlersTest {

    @Test
    @DisplayName("A challenge that only advertised resource_metadata becomes a bare Bearer")
    void bareChallengeLosesResourceMetadata() {
        String challenge =
                "Bearer resource_metadata=\"http://id.localtest.me:8080" + "/.well-known/oauth-protected-resource\"";

        assertThat(ProblemDetailSecurityHandlers.withoutResourceMetadata(challenge))
                .isEqualTo("Bearer");
    }

    @Test
    @DisplayName("The error parameters of a refused token stay, in order")
    void errorParametersAreKept() {
        String challenge = "Bearer error=\"invalid_token\", error_description=\"An error occurred while attempting"
                + " to decode the Jwt: Malformed token\","
                + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\","
                + " resource_metadata=\"http://id.localtest.me:8080/.well-known/oauth-protected-resource\"";

        assertThat(ProblemDetailSecurityHandlers.withoutResourceMetadata(challenge))
                .isEqualTo("Bearer error=\"invalid_token\", error_description=\"An error occurred while attempting"
                        + " to decode the Jwt: Malformed token\","
                        + " error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\"");
    }

    @Test
    @DisplayName("A challenge without resource_metadata, or none at all, is left alone")
    void otherChallengesAreUntouched() {
        assertThat(ProblemDetailSecurityHandlers.withoutResourceMetadata("Bearer error=\"insufficient_scope\""))
                .isEqualTo("Bearer error=\"insufficient_scope\"");
        assertThat(ProblemDetailSecurityHandlers.withoutResourceMetadata(null)).isNull();
    }
}
