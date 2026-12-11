package io.tech.siose.identityprovider.audit;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

/**
 * Test helper: records what the {@value AuditLog#LOGGER_NAME} logger writes while open.
 *
 * <pre>{@code
 * try (AuditCapture audit = AuditCapture.start()) {
 *     ... act ...
 *     assertThat(audit.single()).containsEntry("auditAction", "tenant.suspend");
 * }
 * }</pre>
 */
public final class AuditCapture implements AutoCloseable {

    private final Logger logger = (Logger) LoggerFactory.getLogger(AuditLog.LOGGER_NAME);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            // Copy the MDC now: by the time a test reads the event, the request (and its MDC) is gone.
            event.prepareForDeferredProcessing();
            super.append(event);
        }
    };

    private AuditCapture() {
        appender.start();
        logger.addAppender(appender);
    }

    public static AuditCapture start() {
        return new AuditCapture();
    }

    /** Each audit line's key-value pairs plus its MDC tenant and correlation id, in order. */
    public List<Map<String, Object>> events() {
        return appender.list.stream().map(AuditCapture::fields).toList();
    }

    /** The logging events themselves, for checks on how a line is rendered. */
    public List<ILoggingEvent> rawEvents() {
        return List.copyOf(appender.list);
    }

    /** The formatted messages, for checks over the whole line. */
    public List<String> messages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** The only audit line written; fails if there were none or several. */
    public Map<String, Object> single() {
        List<Map<String, Object>> events = events();
        if (events.size() != 1) {
            throw new AssertionError("Expected exactly one audit event but got " + events);
        }
        return events.getFirst();
    }

    private static Map<String, Object> fields(ILoggingEvent event) {
        Map<String, Object> fields = new LinkedHashMap<>();
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs != null) {
            pairs.forEach(pair -> fields.put(pair.key, pair.value));
        }
        for (String key : List.of("tenantId", "correlationId")) {
            String value = event.getMDCPropertyMap().get(key);
            if (value != null) {
                fields.put(key, value);
            }
        }
        return fields;
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
    }
}
