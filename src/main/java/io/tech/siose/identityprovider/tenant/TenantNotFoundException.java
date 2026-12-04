package io.tech.siose.identityprovider.tenant;

public class TenantNotFoundException extends RuntimeException {

    private final String tenantId;

    public TenantNotFoundException(String tenantId) {
        super("Tenant '" + tenantId + "' not found");
        this.tenantId = tenantId;
    }

    public String tenantId() {
        return tenantId;
    }
}
