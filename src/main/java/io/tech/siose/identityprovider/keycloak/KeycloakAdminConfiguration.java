package io.tech.siose.identityprovider.keycloak;

import io.micrometer.observation.ObservationRegistry;
import io.tech.siose.identityprovider.client.TenantClientStore;
import io.tech.siose.identityprovider.role.TenantRoleStore;
import io.tech.siose.identityprovider.shared.EngineHttpClients;
import io.tech.siose.identityprovider.tenant.TenantStore;
import io.tech.siose.identityprovider.user.TenantUserStore;
import java.io.IOException;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(KeycloakAdminProperties.class)
class KeycloakAdminConfiguration {

    static final String CLIENT_REGISTRATION_ID = "keycloak-admin";
    static final String PRINCIPAL_NAME = "identity-provider-facade";

    @Bean
    OAuth2AuthorizedClientManager keycloakAuthorizedClientManager(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuth2AuthorizedClientService authorizedClientService,
            KeycloakAdminProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        // Keycloak's master realm defaults to a 60s access-token lifespan, which equals Spring's
        // default 60s clock skew and would prevent caching altogether. Refresh 10s before expiry.
        ClientCredentialsOAuth2AuthorizedClientProvider clientCredentialsProvider =
                new ClientCredentialsOAuth2AuthorizedClientProvider();
        clientCredentialsProvider.setClockSkew(Duration.ofSeconds(10));
        clientCredentialsProvider.setAccessTokenResponseClient(
                tokenResponseClient(properties, registry(observationRegistry)));

        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                        clientRegistrationRepository, authorizedClientService);
        manager.setAuthorizedClientProvider(clientCredentialsProvider);
        return manager;
    }

    @Bean
    KeycloakAdminApi keycloakAdminApi(
            KeycloakAdminProperties properties,
            OAuth2AuthorizedClientManager keycloakAuthorizedClientManager,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest.withClientRegistrationId(
                        CLIENT_REGISTRATION_ID)
                .principal(PRINCIPAL_NAME)
                .build();

        return new KeycloakAdminApi(
                RestClient.builder()
                        .baseUrl(properties.baseUrl())
                        .requestFactory(
                                EngineHttpClients.requestFactory(properties.connectTimeout(), properties.readTimeout()))
                        // http.client.requests per URI template, e.g. /admin/realms/{realm}/users (ADR-0017),
                        // and a span per call without the query string (ADR-0019)
                        .observationRegistry(registry(observationRegistry))
                        .observationConvention(new QueryFreeClientRequestObservationConvention())
                        .build(),
                accessTokenSupplier(keycloakAuthorizedClientManager, authorizeRequest));
    }

    /** The application's registry, or a no-op one where metrics aren't set up. */
    private static ObservationRegistry registry(ObjectProvider<ObservationRegistry> observationRegistry) {
        return observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP);
    }

    /**
     * Spring Security's default token client, with the engine timeouts (ADR-0009). The converters and
     * error handler are the ones Spring Security documents as its default setup.
     */
    private static RestClientClientCredentialsTokenResponseClient tokenResponseClient(
            KeycloakAdminProperties properties, ObservationRegistry observationRegistry) {
        RestClient restClient = RestClient.builder()
                .requestFactory(EngineHttpClients.requestFactory(properties.connectTimeout(), properties.readTimeout()))
                .observationRegistry(observationRegistry)
                .observationConvention(new QueryFreeClientRequestObservationConvention())
                .messageConverters(converters -> {
                    converters.clear();
                    converters.add(new FormHttpMessageConverter());
                    converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build();
        RestClientClientCredentialsTokenResponseClient client = new RestClientClientCredentialsTokenResponseClient();
        client.setRestClient(restClient);
        return client;
    }

    /**
     * Supplies the facade's Admin API token. A token endpoint that can't be reached becomes
     * {@link KeycloakUnavailableException} (503); any other failure stays {@link KeycloakTokenException}
     * (502). See ADR-0009.
     */
    static Supplier<String> accessTokenSupplier(
            OAuth2AuthorizedClientManager manager, OAuth2AuthorizeRequest authorizeRequest) {
        return () -> {
            OAuth2AuthorizedClient client;
            try {
                client = manager.authorize(authorizeRequest);
            } catch (OAuth2AuthorizationException ex) {
                if (causedByIo(ex)) {
                    throw new KeycloakUnavailableException("Keycloak token endpoint unreachable", ex);
                }
                throw new KeycloakTokenException(
                        "Failed to authorize OAuth2 client '" + CLIENT_REGISTRATION_ID + "'", ex);
            }
            if (client == null || client.getAccessToken() == null) {
                throw new KeycloakTokenException("Failed to authorize OAuth2 client '" + CLIENT_REGISTRATION_ID + "'");
            }
            return client.getAccessToken().getTokenValue();
        };
    }

    private static boolean causedByIo(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    @Bean
    TenantStore tenantStore(KeycloakAdminApi keycloakAdminApi) {
        return new KeycloakTenantStore(keycloakAdminApi);
    }

    @Bean
    TenantClientStore tenantClientStore(KeycloakAdminApi keycloakAdminApi) {
        return new KeycloakTenantClientStore(keycloakAdminApi);
    }

    @Bean
    TenantUserStore tenantUserStore(KeycloakAdminApi keycloakAdminApi) {
        return new KeycloakTenantUserStore(keycloakAdminApi);
    }

    @Bean
    TenantRoleStore tenantRoleStore(KeycloakAdminApi keycloakAdminApi) {
        return new KeycloakTenantRoleStore(keycloakAdminApi);
    }
}
