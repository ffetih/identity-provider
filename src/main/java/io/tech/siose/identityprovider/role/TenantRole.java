package io.tech.siose.identityprovider.role;

import java.util.Objects;

/** A role a tenant created and can assign to its users (ADR-0008). */
public record TenantRole(RoleName name, String description) {

    public TenantRole {
        Objects.requireNonNull(name, "name must not be null");
    }
}
