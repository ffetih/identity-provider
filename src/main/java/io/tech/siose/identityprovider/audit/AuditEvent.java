package io.tech.siose.identityprovider.audit;

import java.util.Objects;

/**
 * One audit record (ADR-0016). Holds identifiers only: never request bodies, tokens, passwords, or
 * client secrets (I10).
 *
 * @param action stable action name, e.g. {@code user.create} or {@code access.denied}
 * @param outcome success, denied, or failure
 * @param httpStatus the status the caller received
 * @param actor who acted
 * @param tenantId the tenant acted on, or {@code null} if unknown (e.g. a rejected onboarding request)
 * @param resource the resource path acted on (for creations: the new resource's location)
 */
public record AuditEvent(
        String action, AuditOutcome outcome, int httpStatus, AuditActor actor, String tenantId, String resource) {

    public AuditEvent {
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(actor, "actor must not be null");
        Objects.requireNonNull(resource, "resource must not be null");
    }
}
