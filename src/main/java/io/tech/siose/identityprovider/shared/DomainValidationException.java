package io.tech.siose.identityprovider.shared;

import java.util.Objects;

/** Base exception for domain validation errors (the web layer maps it to 400 {@code validation-failed}). */
public abstract class DomainValidationException extends IllegalArgumentException {

    private final String field;

    protected DomainValidationException(String field, String message) {
        super(message);
        this.field = Objects.requireNonNull(field, "field must not be null");
    }

    protected DomainValidationException(String field, String message, Throwable cause) {
        super(message, cause);
        this.field = Objects.requireNonNull(field, "field must not be null");
    }

    public String field() {
        return field;
    }
}
