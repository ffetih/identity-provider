package io.tech.siose.identityprovider.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * Verifies ADR-0002: bootstrap beans and credentials exist only in the {@code bootstrap} profile,
 * so the running facade never holds bootstrap credentials.
 */
@SpringBootTest
@DisplayName("Bootstrap profile isolation (ADR-0002)")
class BootstrapProfileTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("Default profile loads no bootstrap configuration, properties or runner")
    void defaultProfileDoesNotLoadBootstrapBeans() {
        assertThat(context.getBeansOfType(BootstrapConfiguration.class)).isEmpty();
        assertThat(context.getBeansOfType(BootstrapProperties.class)).isEmpty();
        assertThat(context.containsBean("bootstrapRunner")).isFalse();
    }

    @Test
    @DisplayName("BootstrapProperties.toString() never contains secrets (I10)")
    void propertiesToStringHidesSecrets() {
        BootstrapProperties properties = new BootstrapProperties(
                "http://localhost:8180",
                "bootstrap",
                "secret-bootstrap-pass",
                "secret-sa-key",
                "operator",
                "secret-operator-temp",
                "http://localhost:8180");

        assertThat(properties.toString())
                .doesNotContain("secret-bootstrap-pass")
                .doesNotContain("secret-sa-key")
                .doesNotContain("secret-operator-temp")
                .contains("platformFrontendUrl=http://localhost:8180");
    }
}
