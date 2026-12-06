package io.tech.siose.identityprovider.client;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantClientConfiguration {

    @Bean
    TenantClientService tenantClientService(TenantClientStore store) {
        return new TenantClientService(store);
    }
}
