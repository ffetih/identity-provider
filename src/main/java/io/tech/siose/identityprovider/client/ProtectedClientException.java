package io.tech.siose.identityprovider.client;

/** Thrown when a tenant attempts to inspect, modify, rotate, or delete its management client (I7). */
public class ProtectedClientException extends RuntimeException {

    public ProtectedClientException(String clientId) {
        super("Client '" + clientId + "' is protected and cannot be accessed through the Tenant API");
    }
}
