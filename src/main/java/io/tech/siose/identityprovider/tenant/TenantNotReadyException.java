package io.tech.siose.identityprovider.tenant;

public class TenantNotReadyException extends RuntimeException {

    public TenantNotReadyException(String tenantId) {
        super("Tenant '" + tenantId + "' is still provisioning and cannot be modified");
    }
}
