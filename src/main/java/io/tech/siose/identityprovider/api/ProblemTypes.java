package io.tech.siose.identityprovider.api;

import java.net.URI;
import java.util.Objects;

/**
 * RFC 9457 problem type URIs. Domain exceptions carry a transport-neutral {@code code}; the web
 * layer turns it into a URI here, so domain packages never depend on HTTP concepts.
 */
public final class ProblemTypes {

    private static final String PREFIX = "urn:problem:identity-provider:";

    public static final URI VALIDATION_FAILED = of("validation-failed");
    public static final URI UNAUTHORIZED = of("unauthorized");
    public static final URI FORBIDDEN = of("forbidden");
    public static final URI TENANT_NOT_FOUND = of("tenant-not-found");
    public static final URI TENANT_ALREADY_EXISTS = of("tenant-already-exists");
    public static final URI IDENTITY_BACKEND_ERROR = of("identity-backend-error");
    public static final URI IDENTITY_BACKEND_UNAVAILABLE = of("identity-backend-unavailable");
    public static final URI INTERNAL_ERROR = of("internal-error");
    public static final URI TENANT_NOT_READY = of("tenant-not-ready");
    public static final URI TENANT_SUSPENDED = of("tenant-suspended");
    public static final URI CLIENT_NOT_FOUND = of("client-not-found");
    public static final URI CLIENT_ALREADY_EXISTS = of("client-already-exists");
    public static final URI PROTECTED_CLIENT = of("protected-client");
    public static final URI PUBLIC_CLIENT_SECRET = of("public-client-secret");
    public static final URI USER_NOT_FOUND = of("user-not-found");
    public static final URI USER_ALREADY_EXISTS = of("user-already-exists");
    public static final URI ROLE_NOT_FOUND = of("role-not-found");
    public static final URI ROLE_ALREADY_EXISTS = of("role-already-exists");

    /** Seconds a client should wait before retrying after a {@code 503} (ADR-0009). */
    public static final String RETRY_AFTER_SECONDS = "5";

    private ProblemTypes() {}

    /** Builds the problem type URI for a domain error code, e.g. {@code client-already-exists}. */
    public static URI of(String code) {
        Objects.requireNonNull(code, "code must not be null");
        return URI.create(PREFIX + code);
    }
}
