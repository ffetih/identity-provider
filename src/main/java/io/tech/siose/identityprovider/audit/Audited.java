package io.tech.siose.identityprovider.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller method whose every call, successful or not, is written to the audit log
 * (ADR-0016). Only state-changing operations are audited; reads are not.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** Stable action name, e.g. {@code tenant.suspend}; dashboards and alerts filter on it. */
    String value();
}
