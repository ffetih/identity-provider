package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceConflictException;

public class TenantNotReadyException extends ResourceConflictException {

    public TenantNotReadyException(String tenantId) {
        super(
                ProblemTypes.TENANT_NOT_READY,
                "Tenant Not Ready",
                "Tenant '" + tenantId + "' is still provisioning and cannot be modified");
    }
}
