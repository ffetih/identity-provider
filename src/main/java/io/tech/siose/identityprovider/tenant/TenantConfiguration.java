package io.tech.siose.identityprovider.tenant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(TenantProperties.class)
class TenantConfiguration {

    @Bean
    TenantOnboardingService tenantOnboardingService(TenantStore tenantStore, TenantProperties properties) {
        return new TenantOnboardingService(tenantStore, properties.issuerBaseUrl());
    }

    @Bean
    TenantQueryService tenantQueryService(TenantStore tenantStore, TenantProperties properties) {
        return new TenantQueryService(tenantStore, properties.issuerBaseUrl());
    }

    @Bean
    TenantLifecycleService tenantLifecycleService(TenantStore tenantStore, TenantProperties properties) {
        return new TenantLifecycleService(tenantStore, properties.issuerBaseUrl());
    }
}
