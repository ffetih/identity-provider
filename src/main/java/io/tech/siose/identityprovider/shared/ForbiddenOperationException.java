package io.tech.siose.identityprovider.shared;

import java.util.Objects;

/** Base exception for forbidden domain operations (the web layer maps it to 403). */
public abstract class ForbiddenOperationException extends RuntimeException {

    private final String code;
    private final String title;

    protected ForbiddenOperationException(String code, String title, String message) {
        super(message);
        this.code = Objects.requireNonNull(code, "code must not be null");
        this.title = Objects.requireNonNull(title, "title must not be null");
    }

    /** Stable, transport-neutral error code, e.g. {@code client-already-exists}. */
    public String code() {
        return code;
    }

    public String title() {
        return title;
    }
}
