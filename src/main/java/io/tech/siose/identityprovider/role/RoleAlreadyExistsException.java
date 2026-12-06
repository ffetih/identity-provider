package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class RoleAlreadyExistsException extends ResourceConflictException {

    public RoleAlreadyExistsException(String roleName) {
        super("role-already-exists", "Role Already Exists", "Role '" + roleName + "' already exists");
    }
}
