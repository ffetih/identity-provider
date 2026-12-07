package io.tech.siose.identityprovider.client;

import io.tech.siose.identityprovider.tenant.TenantId;
import java.util.List;
import java.util.Optional;

public interface TenantClientStore {

    Optional<TenantClient> find(TenantId tenantId, ClientId clientId);

    List<TenantClient> findAll(TenantId tenantId);

    CreatedTenantClient create(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            TenantClientType type,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris);

    TenantClient update(
            TenantId tenantId,
            ClientId clientId,
            String displayName,
            boolean enabled,
            List<RedirectUri> redirectUris,
            List<RedirectUri> postLogoutRedirectUris);

    void delete(TenantId tenantId, ClientId clientId);

    ClientSecret rotateSecret(TenantId tenantId, ClientId clientId);
}
