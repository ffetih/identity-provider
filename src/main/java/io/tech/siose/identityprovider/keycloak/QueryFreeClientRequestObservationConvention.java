package io.tech.siose.identityprovider.keycloak;

import io.micrometer.common.KeyValue;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;

/**
 * Spring's default convention for engine calls, without the query string in the {@code http.url} span
 * attribute. Some Admin API calls carry a username or a search term in the query, such as
 * {@code /users?username=...}; spans keep the path only, so no personal data reaches the trace backend
 * (ADR-0016 §4, ADR-0019). Metrics are not affected: their {@code uri} tag is the URI template.
 */
final class QueryFreeClientRequestObservationConvention extends DefaultClientRequestObservationConvention {

    @Override
    protected KeyValue requestUri(ClientRequestObservationContext context) {
        KeyValue url = super.requestUri(context);
        return KeyValue.of(url.getKey(), withoutQuery(url.getValue()));
    }

    static String withoutQuery(String url) {
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }
}
