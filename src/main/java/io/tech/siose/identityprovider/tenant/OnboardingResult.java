package io.tech.siose.identityprovider.tenant;

import java.util.Objects;

public record OnboardingResult(Tenant tenant, String issuer, ManagementCredential credential) {

    public OnboardingResult {
        Objects.requireNonNull(tenant, "tenant must not be null");
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("issuer must not be blank");
        }
        Objects.requireNonNull(credential, "credential must not be null");
    }

    // Never expose the management secret if logged (invariant I10).
    @Override
    public String toString() {
        return "OnboardingResult[tenant=" + tenant + ", issuer=" + issuer + ", credential=" + credential + "]";
    }
}
