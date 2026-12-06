package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class TenantAlreadyExistsException extends ResourceConflictException {

    public TenantAlreadyExistsException(String tenantId) {
        super("tenant-already-exists", "Tenant Already Exists", "Tenant '" + tenantId + "' already exists.");
    }
}
