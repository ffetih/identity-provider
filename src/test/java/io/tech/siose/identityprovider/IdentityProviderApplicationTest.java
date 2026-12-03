package io.tech.siose.identityprovider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Smoke test: the default (facade) application context starts with the test configuration.
 */
@SpringBootTest
@DisplayName("Application context")
public class IdentityProviderApplicationTest {
    @Test
    @DisplayName("Default (facade) profile starts with the test configuration")
    void contextLoads() {}
}
