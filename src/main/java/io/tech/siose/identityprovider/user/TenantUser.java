package io.tech.siose.identityprovider.user;

import java.util.Objects;

public record TenantUser(
        UserId id,
        Username username,
        String email,
        String firstName,
        String lastName,
        boolean enabled,
        boolean passwordChangeRequired) {

    public TenantUser {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(username, "username must not be null");
    }
}
