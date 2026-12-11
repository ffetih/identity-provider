package io.tech.siose.identityprovider.audit;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;

/** The audit line's tenant next to the request's tenant in the MDC (ADR-0016, drill D2 finding 10). */
@DisplayName("Audit lines take their tenant through the MDC")
class AuditLogTenantContextTest {

    private final AuditLog auditLog = new AuditLog();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("The tenant is an MDC entry, not a key-value pair, and the request's MDC is left as it was")
    void tenantGoesThroughTheMdcAndTheRequestKeepsItsOwn() {
        MDC.put("tenantId", "acme");

        try (AuditCapture audit = AuditCapture.start()) {
            auditLog.record(assignRole());

            assertThat(audit.single()).containsEntry("tenantId", "acme");
            assertThat(audit.rawEvents().getFirst().getKeyValuePairs())
                    .extracting(pair -> pair.key)
                    .doesNotContain("tenantId");
        }
        assertThat(MDC.get("tenantId")).isEqualTo("acme");
    }

    @Test
    @DisplayName("Outside a request the audit line's tenant doesn't stay in the MDC")
    void tenantDoesNotLeakIntoTheMdc() {
        try (AuditCapture audit = AuditCapture.start()) {
            auditLog.record(assignRole());

            assertThat(audit.single()).containsEntry("tenantId", "acme");
        }
        assertThat(MDC.get("tenantId")).isNull();
    }

    @Test
    @DisplayName("With the tenant already in the MDC, the line still renders as ECS JSON with one tenantId")
    void rendersAsEcsJsonWithOneTenantId() {
        MDC.put("tenantId", "acme");

        try (AuditCapture audit = AuditCapture.start()) {
            auditLog.record(assignRole());

            String json = ecs(audit.rawEvents().getFirst());
            assertThat(json)
                    .contains("\"auditAction\":\"user.role.assign\"")
                    .contains("\"resource\":\"/v1/tenants/acme/users/u1/roles/orders:read\"");
            assertThat(json.split("\"tenantId\":\"acme\"", -1)).hasSize(2);
        }
    }

    private static AuditEvent assignRole() {
        return new AuditEvent(
                "user.role.assign",
                AuditOutcome.SUCCESS,
                204,
                new AuditActor("tenant-client", "tenant-management"),
                "acme",
                "/v1/tenants/acme/users/u1/roles/orders%3Aread");
    }

    /** Renders the event the way the cluster does (LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs). */
    private static String ecs(ILoggingEvent event) {
        LoggerContext context = new LoggerContext();
        context.putObject(Environment.class.getName(), new MockEnvironment());
        StructuredLogEncoder encoder = new StructuredLogEncoder();
        encoder.setContext(context);
        encoder.setFormat("ecs");
        encoder.start();
        try {
            return new String(encoder.encode(event), StandardCharsets.UTF_8);
        } finally {
            encoder.stop();
        }
    }
}
