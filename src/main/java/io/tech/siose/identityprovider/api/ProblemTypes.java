package io.tech.siose.identityprovider.api;

import java.net.URI;

public final class ProblemTypes {

    public static final URI VALIDATION_FAILED = URI.create("urn:problem:identity-provider:validation-failed");
    public static final URI UNAUTHORIZED = URI.create("urn:problem:identity-provider:unauthorized");
    public static final URI FORBIDDEN = URI.create("urn:problem:identity-provider:forbidden");
    public static final URI TENANT_NOT_FOUND = URI.create("urn:problem:identity-provider:tenant-not-found");
    public static final URI TENANT_ALREADY_EXISTS = URI.create("urn:problem:identity-provider:tenant-already-exists");
    public static final URI IDENTITY_BACKEND_ERROR = URI.create("urn:problem:identity-provider:identity-backend-error");
    public static final URI INTERNAL_ERROR = URI.create("urn:problem:identity-provider:internal-error");
    public static final URI TENANT_NOT_READY = URI.create("urn:problem:identity-provider:tenant-not-ready");
    public static final URI TENANT_SUSPENDED = URI.create("urn:problem:identity-provider:tenant-suspended");

    private ProblemTypes() {}
}
