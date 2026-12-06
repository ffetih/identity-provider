package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.shared.ForbiddenOperationException;

/** Thrown when a tenant attempts to inspect, modify, rotate, or delete its management client (I7). */
public class ProtectedClientException extends ForbiddenOperationException {

    public ProtectedClientException(String clientId) {
        super(
                "protected-client",
                "Protected Client",
                "Client '" + clientId + "' is protected and cannot be accessed through the Tenant API");
    }
}
