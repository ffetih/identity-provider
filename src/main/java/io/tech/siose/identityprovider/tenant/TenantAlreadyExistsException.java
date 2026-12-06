package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.api.ProblemTypes;
import io.tech.siose.identityprovider.api.ResourceConflictException;

public class TenantAlreadyExistsException extends ResourceConflictException {

    public TenantAlreadyExistsException(String tenantId) {
        super(ProblemTypes.TENANT_ALREADY_EXISTS, "Tenant Already Exists", "Tenant '" + tenantId + "' already exists.");
    }
}
