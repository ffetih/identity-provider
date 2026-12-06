package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceNotFoundException;

public class TenantNotFoundException extends ResourceNotFoundException {

    public TenantNotFoundException(String tenantId) {
        super(ProblemTypes.TENANT_NOT_FOUND, "Tenant Not Found", "Tenant '" + tenantId + "' was not found.");
    }
}
