package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class TenantNotReadyException extends ResourceConflictException {

    public TenantNotReadyException(String tenantId) {
        super(
                "tenant-not-ready",
                "Tenant Not Ready",
                "Tenant '" + tenantId + "' is still provisioning and cannot be modified");
    }
}
