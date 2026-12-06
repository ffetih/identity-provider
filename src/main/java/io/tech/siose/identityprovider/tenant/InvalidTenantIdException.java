package io.tech.siose.identityprovider.tenant;

import io.tech.siose.identityprovider.shared.DomainValidationException;

public class InvalidTenantIdException extends DomainValidationException {

    public InvalidTenantIdException(String message) {
        super("tenantId", message);
    }
}
