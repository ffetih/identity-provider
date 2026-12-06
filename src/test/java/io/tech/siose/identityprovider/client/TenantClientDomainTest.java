package io.tech.siose.identityprovider.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies {@link ClientId} validation, {@link RedirectUri} strict HTTPS/localhost rules (plan
 * §4.4), and secret redaction in {@code toString()} (I10).
 */
@DisplayName("Tenant OIDC client domain value objects (plan §4.4, I10)")
class TenantClientDomainTest {

    @ParameterizedTest
    @ValueSource(strings = {"web-app", "spa_v2", "svc.billing.1", "a1b"})
    @DisplayName("Accepts valid lowercase client ID slugs")
    void acceptsValidClientIds(String slug) {
        assertThat(new ClientId(slug).value()).isEqualTo(slug);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "ab", "WebApp", "-app", "app-", "app/1", "app 1"})
    @DisplayName("Rejects invalid client IDs with InvalidClientIdException")
    void rejectsInvalidClientIds(String slug) {
        assertThatThrownBy(() -> new ClientId(slug)).isInstanceOf(InvalidClientIdException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://app.example.com/callback",
                "https://app.example.com:8443/oidc/cb?mode=web",
                "http://localhost:3000/callback",
                "http://127.0.0.1:8080/cb"
            })
    @DisplayName("Accepts absolute HTTPS redirect URIs and localhost/127.0.0.1 HTTP URIs (plan §4.4)")
    void acceptsValidRedirectUris(String uri) {
        assertThat(new RedirectUri(uri).value()).isEqualTo(uri);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "  ",
                "/relative/callback",
                "http://app.example.com/callback",
                "https://app.example.com/callback#frag",
                "https://*.example.com/callback",
                "https://app.example.com/*",
                "javascript:alert(1)"
            })
    @DisplayName("Rejects non-HTTPS, relative, fragment, and wildcard redirect URIs (plan §4.4)")
    void rejectsInvalidRedirectUris(String uri) {
        assertThatThrownBy(() -> new RedirectUri(uri)).isInstanceOf(InvalidRedirectUriException.class);
    }

    @Test
    @DisplayName("ClientSecret and CreatedTenantClient toString() never expose the secret (I10)")
    void toStringHidesClientSecret() {
        String secret = "super-secret-oidc-client-key";
        ClientId id = new ClientId("billing-svc");
        TenantClient client = new TenantClient(id, "Billing Service", TenantClientType.SERVICE_M2M, true, List.of());

        ClientSecret rotated = new ClientSecret(id, secret);
        CreatedTenantClient created = new CreatedTenantClient(client, secret);

        assertThat(rotated.toString()).doesNotContain(secret);
        assertThat(created.toString()).doesNotContain(secret);
    }
}
