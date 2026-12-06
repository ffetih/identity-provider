package io.tech.siose.identityprovider.user;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantUserConfiguration {

    @Bean
    TenantUserService tenantUserService(TenantUserStore store) {
        return new TenantUserService(store);
    }
}
