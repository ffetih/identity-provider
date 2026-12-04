package io.tech.siose.identityprovider.tenant;

public record ManagementCredential(String clientId, String clientSecret) {

    public ManagementCredential {
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("clientId must not be blank");
        }
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalArgumentException("clientSecret must not be blank");
        }
    }

    // Never expose clientSecret if logged (invariant I10).
    @Override
    public String toString() {
        return "ManagementCredential[clientId=" + clientId + "]";
    }
}
