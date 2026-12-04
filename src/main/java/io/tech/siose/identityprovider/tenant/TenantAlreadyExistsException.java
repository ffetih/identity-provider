package io.tech.siose.identityprovider.tenant;

public class TenantAlreadyExistsException extends RuntimeException {

    private final String tenantId;

    public TenantAlreadyExistsException(String tenantId) {
        super("Tenant '" + tenantId + "' already exists");
        this.tenantId = tenantId;
    }

    public String tenantId() {
        return tenantId;
    }
}
