package io.tech.siose.identityprovider.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Probes and scrapes on the management port have no request observation: their security observations
 * must not start traces of their own (ADR-0019).
 */
@DisplayName("Security observations only inside a request observation (ADR-0019)")
class SecurityObservationsInsideRequestsTest {

    private final ObservationRegistry registry = ObservationRegistry.create();

    @BeforeEach
    void setUp() {
        // A registry without handlers hands out no-op observations for everything; this one records.
        registry.observationConfig().observationHandler(context -> true);
        registry.observationConfig().observationPredicate(new SecurityObservationsInsideRequests(() -> registry));
    }

    @Test
    @DisplayName("Without a request observation, the security filter chain isn't observed")
    void securityWithoutParentIsDropped() {
        assertThat(Observation.createNotStarted("spring.security.filterchains", registry)
                        .isNoop())
                .isTrue();
    }

    @Test
    @DisplayName("Inside a request observation, the security filter chain is observed")
    void securityInsideRequestIsKept() {
        Observation request = Observation.start("http.server.requests", registry);
        try (Observation.Scope scope = request.openScope()) {
            assertThat(Observation.createNotStarted("spring.security.filterchains", registry)
                            .isNoop())
                    .isFalse();
        } finally {
            request.stop();
        }
    }

    @Test
    @DisplayName("Other observations are not affected")
    void otherObservationsAreKept() {
        assertThat(Observation.createNotStarted("http.client.requests", registry)
                        .isNoop())
                .isFalse();
    }
}
