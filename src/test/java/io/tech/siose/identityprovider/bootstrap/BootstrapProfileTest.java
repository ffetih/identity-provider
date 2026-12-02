package io.tech.siose.identityprovider.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

@SpringBootTest
class BootstrapProfileTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void defaultProfileDoesNotLoadBootstrapBeans() {
        assertThat(context.getBeansOfType(BootstrapConfiguration.class)).isEmpty();
        assertThat(context.getBeansOfType(BootstrapProperties.class)).isEmpty();
        assertThat(context.containsBean("bootstrapRunner")).isFalse();
    }

    @Test
    void propertiesToStringHidesSecrets() {
        BootstrapProperties properties = new BootstrapProperties(
                "http://localhost:8180",
                "bootstrap",
                "secret-bootstrap-pass",
                "secret-sa-key",
                "operator",
                "secret-operator-temp");

        assertThat(properties.toString())
                .doesNotContain("secret-bootstrap-pass")
                .doesNotContain("secret-sa-key")
                .doesNotContain("secret-operator-temp");
    }
}
