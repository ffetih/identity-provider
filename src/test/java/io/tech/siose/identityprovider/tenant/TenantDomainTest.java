package io.tech.siose.identityprovider.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Verifies TenantId slug/reserved-name rules (plan §3.4), ADR-0005 status mapping, and I10 secret redaction. */
@DisplayName("Tenant domain value objects and status mapping")
class TenantDomainTest {

    @ParameterizedTest
    @ValueSource(strings = {"acme", "a1b", "my-company-2026"})
    @DisplayName("Accepts valid lowercase alphanumeric slugs")
    void acceptsValidTenantIds(String slug) {
        assertThat(new TenantId(slug).value()).isEqualTo(slug);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "ab", "Acme", "-acme", "acme-", "acme_1", "acme/1"})
    @DisplayName("Rejects invalid tenant slugs")
    void rejectsInvalidTenantIds(String slug) {
        assertThatThrownBy(() -> new TenantId(slug)).isInstanceOf(InvalidTenantIdException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"master", "platform", "admin", "system"})
    @DisplayName("Rejects reserved platform names (plan §3.4)")
    void rejectsReservedTenantIds(String reserved) {
        assertThatThrownBy(() -> new TenantId(reserved))
                .isInstanceOf(InvalidTenantIdException.class)
                .hasMessageContaining("reserved");
    }

    @Test
    @DisplayName("Maps ADR-0005 enabled/state combinations and fails closed to PROVISIONING")
    void mapsStatusAndFailsClosed() {
        assertThat(TenantStatus.from(false, TenantStatus.STATE_PROVISIONING)).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(TenantStatus.from(true, TenantStatus.STATE_READY)).isEqualTo(TenantStatus.ACTIVE);
        assertThat(TenantStatus.from(false, TenantStatus.STATE_READY)).isEqualTo(TenantStatus.SUSPENDED);

        // Fail closed on inconsistent or missing state
        assertThat(TenantStatus.from(true, TenantStatus.STATE_PROVISIONING)).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(TenantStatus.from(true, null)).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(TenantStatus.from(false, null)).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(TenantStatus.from(true, "UNKNOWN")).isEqualTo(TenantStatus.PROVISIONING);
    }

    @Test
    @DisplayName("ManagementCredential and OnboardingResult toString() never expose the secret (I10)")
    void toStringHidesManagementSecret() {
        String secret = "super-secret-tenant-key";
        ManagementCredential credential = new ManagementCredential("tenant-management", secret);
        Tenant tenant = new Tenant(new TenantId("acme"), "Acme Corp", TenantStatus.ACTIVE, Instant.now());
        OnboardingResult result = new OnboardingResult(tenant, "https://auth.example.com/realms/acme", credential);

        assertThat(credential.toString()).doesNotContain(secret);
        assertThat(result.toString()).doesNotContain(secret);
    }
}
