package io.tech.siose.identityprovider.client;

public enum TenantClientType {
    WEB_CONFIDENTIAL,
    PUBLIC_PKCE,
    SERVICE_M2M;

    public boolean isConfidential() {
        return this == WEB_CONFIDENTIAL || this == SERVICE_M2M;
    }

    public boolean requiresRedirectUris() {
        return this == WEB_CONFIDENTIAL || this == PUBLIC_PKCE;
    }
}
