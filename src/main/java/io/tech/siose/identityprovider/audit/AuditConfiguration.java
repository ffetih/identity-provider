package io.tech.siose.identityprovider.audit;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Audit logging for the Operator and Tenant APIs (ADR-0016). */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class AuditConfiguration implements WebMvcConfigurer {

    private final AuditLog auditLog;

    AuditConfiguration(ObjectProvider<MeterRegistry> meterRegistry) {
        this.auditLog = new AuditLog(meterRegistry.getIfUnique());
    }

    @Bean
    AuditLog auditLog() {
        return auditLog;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuditInterceptor(auditLog)).addPathPatterns("/v1/**");
    }
}
