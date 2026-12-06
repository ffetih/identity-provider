package io.tech.siose.identityprovider.role;

import io.tech.siose.identityprovider.user.TenantUserStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantRoleConfiguration {

    @Bean
    TenantRoleService tenantRoleService(TenantRoleStore roleStore, TenantUserStore userStore) {
        return new TenantRoleService(roleStore, userStore);
    }
}
