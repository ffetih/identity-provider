package io.tech.siose.identityprovider.api;

import java.net.URI;
import java.util.Objects;

/** Base exception for missing resources mapped to HTTP 404 ProblemDetail. */
public abstract class ResourceNotFoundException extends RuntimeException {

    private final URI problemType;
    private final String title;

    protected ResourceNotFoundException(URI problemType, String title, String message) {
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
