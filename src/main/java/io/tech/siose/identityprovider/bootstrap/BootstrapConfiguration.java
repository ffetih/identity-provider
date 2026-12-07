package io.tech.siose.identityprovider.bootstrap;

import io.tech.siose.identityprovider.keycloak.BootstrapCredentials;
import io.tech.siose.identityprovider.keycloak.BootstrapResult;
import io.tech.siose.identityprovider.keycloak.KeycloakBootstrap;
import io.tech.siose.identityprovider.shared.EngineHttpClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.client.RestClient;

@Configuration
@Profile("bootstrap")
@EnableConfigurationProperties(BootstrapProperties.class)
class BootstrapConfiguration {

    private static final Logger log = LoggerFactory.getLogger(BootstrapConfiguration.class);

    @Bean
    ApplicationRunner bootstrapRunner(BootstrapProperties properties) {
        return args -> {
            BootstrapCredentials credentials = new BootstrapCredentials(
                    properties.adminUsername(),
                    properties.adminPassword(),
                    properties.serviceAccountSecret(),
                    properties.operatorUsername(),
                    properties.operatorTemporaryPassword());

            BootstrapResult result = new KeycloakBootstrap(
                            RestClient.builder()
                                    .baseUrl(properties.keycloakUrl())
                                    .requestFactory(EngineHttpClients.requestFactory(
                                            EngineHttpClients.DEFAULT_CONNECT_TIMEOUT,
                                            EngineHttpClients.DEFAULT_READ_TIMEOUT))
                                    .build(),
                            properties.platformFrontendUrl())
                    .run(credentials);

            switch (result) {
                case BOOTSTRAPPED ->
                    log.info(
                            "Keycloak bootstrap completed (keycloakUrl={}, operator={})",
                            properties.keycloakUrl(),
                            properties.operatorUsername());
                case ALREADY_BOOTSTRAPPED ->
                    log.info("Keycloak is already bootstrapped (keycloakUrl={})", properties.keycloakUrl());
            }
        };
    }
}
