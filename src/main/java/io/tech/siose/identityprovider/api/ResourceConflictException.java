package io.tech.siose.identityprovider.api;

import java.net.URI;
import java.util.Objects;

/** Base exception for state or uniqueness conflicts mapped to HTTP 409 ProblemDetail. */
public abstract class ResourceConflictException extends RuntimeException {

    private final URI problemType;
    private final String title;

    protected ResourceConflictException(URI problemType, String title, String message) {
        super(message);
        this.problemType = Objects.requireNonNull(problemType, "problemType must not be null");
        this.title = Objects.requireNonNull(title, "title must not be null");
    }

    public URI problemType() {
        return problemType;
    }

    public String title() {
        return title;
    }
}
