package io.tech.siose.identityprovider.security;

import io.tech.siose.identityprovider.audit.AuditLog;
import io.tech.siose.identityprovider.shared.EngineHttpClients;
import io.tech.siose.identityprovider.tenant.TenantStore;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties({OperatorSecurityProperties.class, TenantSecurityProperties.class})
class SecurityConfiguration implements WebMvcConfigurer {

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new AuthenticatedTenantArgumentResolver());
    }

    @Bean
    ProblemDetailSecurityHandlers problemDetailSecurityHandlers(JsonMapper jsonMapper, AuditLog auditLog) {
        return new ProblemDetailSecurityHandlers(jsonMapper, auditLog);
    }

    @Bean
    @Order(1)
    SecurityFilterChain operatorSecurityFilterChain(
            HttpSecurity http, JwtDecoder operatorJwtDecoder, ProblemDetailSecurityHandlers errorHandlers)
            throws Exception {
        JwtAuthenticationConverter jwtAuthenticationConverter = new JwtAuthenticationConverter();
        jwtAuthenticationConverter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRolesConverter());

        return http.securityMatcher("/v1/operator/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(errorHandlers.bearerAuthenticationEntryPoint())
                        .accessDeniedHandler(errorHandlers.bearerAccessDeniedHandler()))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("operator"))
                .oauth2ResourceServer(
                        oauth2 -> oauth2.authenticationEntryPoint(errorHandlers.bearerAuthenticationEntryPoint())
                                .accessDeniedHandler(errorHandlers.bearerAccessDeniedHandler())
                                .jwt(jwt -> jwt.decoder(operatorJwtDecoder)
                                        .jwtAuthenticationConverter(jwtAuthenticationConverter)))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain tenantSecurityFilterChain(
            HttpSecurity http,
            TenantAuthenticationManagerResolver tenantAuthenticationManagerResolver,
            ProblemDetailSecurityHandlers errorHandlers)
            throws Exception {
        return http.securityMatcher("/v1/tenants/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(errorHandlers.bearerAuthenticationEntryPoint())
                        .accessDeniedHandler(errorHandlers.tenantAccessDeniedHandler()))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("tenant_management"))
                .oauth2ResourceServer(
                        oauth2 -> oauth2.authenticationEntryPoint(errorHandlers.bearerAuthenticationEntryPoint())
                                .accessDeniedHandler(errorHandlers.tenantAccessDeniedHandler())
                                .authenticationManagerResolver(tenantAuthenticationManagerResolver))
                .build();
    }

    /**
     * Everything else is denied. The actuator paths are open because they are served only on the
     * management port (ADR-0017): unreachable through the Ingress, and opened by a NetworkPolicy to
     * the kubelet's probes and the monitoring namespace only. On the application port they don't
     * exist.
     */
    @Bean
    @Order(3)
    SecurityFilterChain fallbackSecurityFilterChain(HttpSecurity http, ProblemDetailSecurityHandlers errorHandlers)
            throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(errorHandlers.forbiddenEntryPoint())
                        .accessDeniedHandler(errorHandlers.bearerAccessDeniedHandler()))
                .authorizeHttpRequests(
                        auth -> auth.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus")
                                .permitAll()
                                .anyRequest()
                                .denyAll())
                .build();
    }

    @Bean
    TenantAuthenticationManagerResolver tenantAuthenticationManagerResolver(
            TenantStore tenantStore, TenantSecurityProperties properties) {
        return new TenantAuthenticationManagerResolver(
                tenantStore, properties.issuerBaseUrl(), properties.keycloak().baseUrl(), jwksClient(properties));
    }

    @Bean
    JwtDecoder operatorJwtDecoder(OperatorSecurityProperties properties, TenantSecurityProperties engine) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri())
                .restOperations(jwksClient(engine))
                .build();
        decoder.setJwtValidator(operatorJwtValidator(properties.issuer(), properties.audience()));
        return new BackendAwareJwtDecoder(decoder);
    }

    /** Fetches signing keys (JWKS) with the engine timeouts, so a dead engine answers 503 fast (ADR-0009). */
    private static RestTemplate jwksClient(TenantSecurityProperties properties) {
        return EngineHttpClients.restTemplate(
                properties.keycloak().connectTimeout(), properties.keycloak().readTimeout());
    }

    static OAuth2TokenValidator<Jwt> operatorJwtValidator(String issuer, String audience) {
        OAuth2TokenValidator<Jwt> withIssuer = JwtValidators.createDefaultWithIssuer(issuer);
        OAuth2TokenValidator<Jwt> withAudience =
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(withIssuer, withAudience);
    }
}
