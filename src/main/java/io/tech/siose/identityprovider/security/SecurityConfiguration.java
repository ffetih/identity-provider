package io.tech.siose.identityprovider.security;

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
import tools.jackson.databind.json.JsonMapper;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(OperatorSecurityProperties.class)
class SecurityConfiguration {

    @Bean
    ProblemDetailSecurityHandlers problemDetailSecurityHandlers(JsonMapper jsonMapper) {
        return new ProblemDetailSecurityHandlers(jsonMapper);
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
    SecurityFilterChain fallbackSecurityFilterChain(HttpSecurity http, ProblemDetailSecurityHandlers errorHandlers)
            throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(errorHandlers.forbiddenEntryPoint())
                        .accessDeniedHandler(errorHandlers.bearerAccessDeniedHandler()))
                .authorizeHttpRequests(auth -> auth.requestMatchers("/actuator/health", "/actuator/health/**")
                        .permitAll()
                        .anyRequest()
                        .denyAll())
                .build();
    }

    @Bean
    JwtDecoder operatorJwtDecoder(OperatorSecurityProperties properties) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri()).build();
        decoder.setJwtValidator(operatorJwtValidator(properties.issuer(), properties.audience()));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> operatorJwtValidator(String issuer, String audience) {
        OAuth2TokenValidator<Jwt> withIssuer = JwtValidators.createDefaultWithIssuer(issuer);
        OAuth2TokenValidator<Jwt> withAudience =
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(withIssuer, withAudience);
    }
}
