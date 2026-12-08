package io.tech.siose.identityprovider.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.mock.http.client.MockClientHttpRequest;

/** Engine-call spans keep the URL path but drop the query, where usernames and search terms go (ADR-0019). */
@DisplayName("Engine-call spans: http.url without the query string (ADR-0019)")
class QueryFreeClientRequestObservationConventionTest {

    private final QueryFreeClientRequestObservationConvention convention =
            new QueryFreeClientRequestObservationConvention();

    @Test
    @DisplayName("A username in the query doesn't reach the span")
    void queryIsDropped() {
        assertThat(httpUrl("http://keycloak:8080/admin/realms/acme/users?username=alice@example.com&exact=true"))
                .isEqualTo("http://keycloak:8080/admin/realms/acme/users");
    }

    @Test
    @DisplayName("A URL without a query stays as it is")
    void pathIsKept() {
        assertThat(httpUrl("http://keycloak:8080/admin/realms/acme/roles"))
                .isEqualTo("http://keycloak:8080/admin/realms/acme/roles");
    }

    @Test
    @DisplayName("The URI template for metrics still names the query parameter, not its value")
    void metricsTagIsTheTemplate() {
        ClientRequestObservationContext context = context("http://keycloak:8080/admin/realms/acme/users?search=bob");
        context.setUriTemplate("/admin/realms/{realm}/users?search={search}");

        assertThat(convention.getLowCardinalityKeyValues(context).stream().map(KeyValue::getValue))
                .noneMatch(value -> value.contains("bob"));
    }

    private String httpUrl(String url) {
        return convention.getHighCardinalityKeyValues(context(url)).stream()
                .filter(keyValue -> keyValue.getKey().equals("http.url"))
                .findFirst()
                .orElseThrow()
                .getValue();
    }

    private static ClientRequestObservationContext context(String url) {
        return new ClientRequestObservationContext(new MockClientHttpRequest(HttpMethod.GET, URI.create(url)));
    }
}
