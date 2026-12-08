package io.tech.siose.identityprovider.security;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import java.util.function.Supplier;

/**
 * Keeps Spring Security's observations only inside a request observation (ADR-0019).
 *
 * <p>On the application port, Spring's HTTP server observation wraps the security filter chain, so its
 * spans become children of the request's {@code http get} span. The management port (ADR-0017) has no
 * request observation: every probe and every Prometheus scrape would start its own trace with nothing
 * but {@code security filterchain} spans, a few per second, burying the requests that matter. Without a
 * parent, a security observation is not created at all, so no span and no timer.
 */
final class SecurityObservationsInsideRequests implements ObservationPredicate {

    private static final String SECURITY_PREFIX = "spring.security.";

    private final Supplier<ObservationRegistry> registry;

    SecurityObservationsInsideRequests(Supplier<ObservationRegistry> registry) {
        this.registry = registry;
    }

    @Override
    public boolean test(String name, Observation.Context context) {
        if (!name.startsWith(SECURITY_PREFIX)) {
            return true;
        }
        return context.getParentObservation() != null || registry.get().getCurrentObservation() != null;
    }
}
