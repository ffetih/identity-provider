package io.tech.siose.identityprovider.audit;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Writes audit records to the {@value #LOGGER_NAME} logger (ADR-0016).
 *
 * <p>Each record is one log line. The fields are attached as SLF4J key-value pairs, so structured
 * (JSON) logging emits them as separate fields, including {@code "audit": true} to tell audit
 * lines from application lines. The message repeats them for the human-readable console format.
 * The correlation id comes from the MDC set by {@code CorrelationIdFilter}.
 *
 * <p>Each record also counts toward {@value #EVENTS_METRIC}, tagged with the action and the outcome
 * only (ADR-0017): enough to graph and alert on, for example, a burst of {@code auth.rejected},
 * without putting tenants or actors into metric labels. The log line stays the place for details.
 */
public class AuditLog {

    public static final String LOGGER_NAME = "AUDIT";
    public static final String EVENTS_METRIC = "identity.provider.audit.events";

    private static final Logger log = LoggerFactory.getLogger(LOGGER_NAME);
    private static final int MAX_VALUE_LENGTH = 200;

    private final MeterRegistry meterRegistry;

    /** Logs only, no metric. */
    public AuditLog() {
        this(null);
    }

    /** Logs and counts; a {@code null} registry means logs only. */
    public AuditLog(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void record(AuditEvent event) {
        String tenantId = event.tenantId() == null ? null : safe(event.tenantId());
        String resource = safe(event.resource());

        LoggingEventBuilder line = log.atInfo()
                .addKeyValue("audit", true)
                .addKeyValue("auditAction", event.action())
                .addKeyValue("auditOutcome", event.outcome().value())
                .addKeyValue("httpStatus", event.httpStatus())
                .addKeyValue("actorType", event.actor().type())
                .addKeyValue("actor", safe(event.actor().id()))
                .addKeyValue("resource", resource);
        if (tenantId != null) {
            line = line.addKeyValue("tenantId", tenantId);
        }
        line.log(
                "AUDIT {} {} (status={}) actor={}:{} tenant={} resource={} correlationId={}",
                event.action(),
                event.outcome().value(),
                event.httpStatus(),
                event.actor().type(),
                safe(event.actor().id()),
                tenantId == null ? "-" : tenantId,
                resource,
                MDC.get("correlationId"));
        if (meterRegistry != null) {
            meterRegistry
                    .counter(
                            EVENTS_METRIC,
                            "action",
                            event.action(),
                            "outcome",
                            event.outcome().value())
                    .increment();
        }
    }

    /** Path values arrive URL-decoded: strip control characters so a value can't forge a log line. */
    static String safe(String value) {
        String cleaned = value.replaceAll("\\p{Cntrl}", "_");
        return cleaned.length() > MAX_VALUE_LENGTH ? cleaned.substring(0, MAX_VALUE_LENGTH) + "…" : cleaned;
    }
}
