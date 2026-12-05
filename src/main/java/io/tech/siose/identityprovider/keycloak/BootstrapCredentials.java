package io.tech.siose.identityprovider.keycloak;

public record BootstrapCredentials(
        String bootstrapUsername,
        String bootstrapPassword,
        String serviceAccountSecret,
        String operatorUsername,
        String operatorTemporaryPassword) {
    public BootstrapCredentials {
        requireNotBlank(bootstrapUsername, "bootstrapUsername");
        requireNotBlank(bootstrapPassword, "bootstrapPassword");
        requireNotBlank(serviceAccountSecret, "serviceAccountSecret");
        requireNotBlank(operatorUsername, "operatorUsername");
        requireNotBlank(operatorTemporaryPassword, "operatorTemporaryPassword");
    }

    private static void requireNotBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    // Never expose passwords or secrets if this config is logged (invariant I10).
    @Override
    public String toString() {
        return "BootstrapCredentials[bootstrapUsername=" + bootstrapUsername + ", operatorUsername=" + operatorUsername
                + "]";
    }
}
