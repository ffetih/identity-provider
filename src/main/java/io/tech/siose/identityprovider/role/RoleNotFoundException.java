package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.shared.ResourceNotFoundException;

public class RoleNotFoundException extends ResourceNotFoundException {

    public RoleNotFoundException(String roleName) {
        super("role-not-found", "Role Not Found", "Role '" + roleName + "' was not found");
    }
}
