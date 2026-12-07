package io.tech.siose.identityprovider.shared;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * HTTP clients for calls to the identity engine, with timeouts (ADR-0009).
 *
 * <p>Without a connect timeout, a request to an engine whose packets are dropped (a NetworkPolicy
 * without the right rule, a firewall, a frozen node) waits for the operating system's TCP timeout,
 * about two minutes on Linux, instead of failing fast with {@code 503}. Without a read timeout, a
 * frozen engine holds the request forever.
 *
 * <p>HTTP/1.1 on purpose: the engine is reached over plain {@code http} inside the cluster, where
 * an HTTP/2 upgrade gains nothing and some proxies mishandle it.
 */
public final class EngineHttpClients {

    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    private EngineHttpClients() {}

    /** A request factory for {@code RestClient}s that call the engine. */
    public static ClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        Objects.requireNonNull(connectTimeout, "connectTimeout must not be null");
        Objects.requireNonNull(readTimeout, "readTimeout must not be null");
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    /** A {@code RestTemplate} for libraries that take one, such as the JWKS fetch of {@code NimbusJwtDecoder}. */
    public static RestTemplate restTemplate(Duration connectTimeout, Duration readTimeout) {
        return new RestTemplate(requestFactory(connectTimeout, readTimeout));
    }
}
