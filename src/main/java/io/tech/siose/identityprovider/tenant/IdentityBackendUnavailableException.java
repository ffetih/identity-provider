package io.tech.siose.identityprovider.tenant;

/**
 * The identity engine could not be reached at all (connection refused, timeout, DNS), as opposed to
 * answering with an error. The API answers {@code 503} with {@code Retry-After} (ADR-0009).
 */
public class IdentityBackendUnavailableException extends IdentityBackendException {

    protected IdentityBackendUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
