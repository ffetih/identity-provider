package io.tech.siose.identityprovider.security;

import io.swagger.v3.oas.annotations.Parameter;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Injects the authenticated {@link io.tech.siose.identityprovider.tenant.Tenant} resolved by
 * {@link TenantAuthenticationManagerResolver} after verifying that it matches the {@code {tenantId}}
 * path variable (ADR-0006, I5).
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Parameter(hidden = true)
public @interface AuthenticatedTenant {}
