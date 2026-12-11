package io.tech.siose.identityprovider.audit;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.web.util.UriUtils;

/**
 * Writes audit records to the {@value #LOGGER_NAME} logger (ADR-0016).
 *
 * <p>Each record is one log line. The fields are attached as SLF4J key-value pairs, so structured
 * (JSON) logging emits them as separate fields, including {@code "audit": true} to tell audit
 * lines from application lines. The message repeats them for the human-readable console format.
 * The correlation id comes from the MDC set by {@code CorrelationIdFilter}.
 *
 * <p>The tenant goes into the MDC for the line, not in a key-value pair. During a request
 * {@code TenantLogContextInterceptor} already has it there, and Spring Boot's ECS JSON refuses a
 * name that is both an MDC entry and a key-value pair ("Duplicate nested pairs"): the line would
 * be lost. One source for {@code tenantId} also means one JSON field for every line of the request.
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
    // The same MDC key as TenantLogContextInterceptor's (the audit package depends on no other).
    private static final String TENANT_ID = "tenantId";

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
        String resource = safe(decodePath(event.resource()));

        LoggingEventBuilder line = log.atInfo()
                .addKeyValue("audit", true)
                .addKeyValue("auditAction", event.action())
                .addKeyValue("auditOutcome", event.outcome().value())
                .addKeyValue("httpStatus", event.httpStatus())
                .addKeyValue("actorType", event.actor().type())
                .addKeyValue("actor", safe(event.actor().id()))
                .addKeyValue("resource", resource);
        String requestTenantId = MDC.get(TENANT_ID);
        if (tenantId != null) {
            MDC.put(TENANT_ID, tenantId);
        }
        try {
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
        } finally {
            restoreTenantId(requestTenantId);
        }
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

    /** Leaves the MDC as the request had it: the interceptor's tenant, or none. */
    private static void restoreTenantId(String requestTenantId) {
        if (requestTenantId != null) {
            MDC.put(TENANT_ID, requestTenantId);
        } else {
            MDC.remove(TENANT_ID);
        }
    }

    /**
     * The resource comes from the request URI as the client sent it, so {@code orders:read} may
     * arrive as {@code orders%3Aread}. Decoded, one resource is always written the same way and a
     * search for it finds every line. A value that isn't valid percent-encoding is kept as sent.
     * {@link #safe} runs afterwards, so an encoded line break ({@code %0A}) is neutralised too.
     */
    static String decodePath(String value) {
        try {
            return UriUtils.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notPercentEncoded) {
            return value;
        }
    }

    /** Values are decoded by now: strip control characters so a value can't forge a log line. */
    static String safe(String value) {
        String cleaned = value.replaceAll("\\p{Cntrl}", "_");
        return cleaned.length() > MAX_VALUE_LENGTH ? cleaned.substring(0, MAX_VALUE_LENGTH) + "…" : cleaned;
    }
}
