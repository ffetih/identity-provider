package io.tech.siose.identityprovider.tenant;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

public class TenantOnboardingService {

    private final TenantStore store;
    private final String publicBaseUrl;
    private final Clock clock;

    public TenantOnboardingService(TenantStore store, String publicBaseUrl) {
        this(store, publicBaseUrl, Clock.systemUTC());
    }

    public TenantOnboardingService(TenantStore store, String publicBaseUrl, Clock clock) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        String normalized = publicBaseUrl == null ? null : stripTrailingSlashes(publicBaseUrl);
        if (normalized == null || normalized.isBlank()) {
            throw new IllegalArgumentException("publicBaseUrl must not be blank");
        }
        this.publicBaseUrl = normalized;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Onboards a new tenant or resumes an interrupted {@code PROVISIONING} attempt (ADR-0005).
     * A resumed onboarding keeps the {@code displayName} and {@code createdAt} from the first
     * attempt and always generates a fresh management secret.
     */
    public OnboardingResult onboard(TenantId id, String displayName) {
        Objects.requireNonNull(id, "id must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }

        Optional<Tenant> existing = store.find(id);
        if (existing.isPresent()) {
            if (existing.get().status() != TenantStatus.PROVISIONING) {
                throw new TenantAlreadyExistsException(id.value());
            }
        } else {
            store.createProvisioning(id, displayName, clock.instant());
        }

        ManagementCredential credential = store.configure(id);
        store.markReady(id);

        Tenant ready = store.find(id)
                .orElseThrow(() -> new IllegalStateException("Tenant '" + id + "' not found after onboarding"));
        String issuer = publicBaseUrl + "/realms/" + id.value();
        return new OnboardingResult(ready, issuer, credential);
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
