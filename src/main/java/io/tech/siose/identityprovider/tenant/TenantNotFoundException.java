package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.shared.ResourceNotFoundException;

public class TenantNotFoundException extends ResourceNotFoundException {

    public TenantNotFoundException(String tenantId) {
        super("tenant-not-found", "Tenant Not Found", "Tenant '" + tenantId + "' was not found.");
    }
}
