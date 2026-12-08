package io.tech.siose.identityprovider.security;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SecurityObservationConfiguration {

    /** Spring Boot adds every {@link ObservationPredicate} bean to the observation registry. */
    @Bean
    ObservationPredicate securityObservationsInsideRequests(ObjectProvider<ObservationRegistry> registry) {
        return new SecurityObservationsInsideRequests(registry::getObject);
    }
}
