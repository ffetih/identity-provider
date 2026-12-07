package io.tech.siose.identityprovider.tenantapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.audit.Audited;
import io.tech.siose.identityprovider.role.RoleName;
import io.tech.siose.identityprovider.role.TenantRoleService;
import io.tech.siose.identityprovider.security.AuthenticatedTenant;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenantapi.TenantRoleController.RoleListResponse;
import io.tech.siose.identityprovider.user.UserId;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant API for the roles of one user (plan §5.2, ADR-0008). Assign and unassign are idempotent
 * {@code PUT} and {@code DELETE}; only tenant users can hold roles, so a service-account or another
 * tenant's user ID is 404.
 */
@Tag(name = "Roles")
@RestController
@RequestMapping("/v1/tenants/{tenantId}/users/{userId}/roles")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantUserRoleController {

    private static final Logger log = LoggerFactory.getLogger(TenantUserRoleController.class);

    private final TenantRoleService roleService;

    TenantUserRoleController(TenantRoleService roleService) {
        this.roleService = Objects.requireNonNull(roleService, "roleService must not be null");
    }

    @GetMapping
    @Operation(
            operationId = "listTenantUserRoles",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    RoleListResponse list(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId) {
        return TenantRoleController.toRoleListResponse(roleService.userRoles(tenant.id(), new UserId(userId)));
    }

    @Audited("user.role.assign")
    @PutMapping("/{roleName}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "assignTenantUserRole",
            description = "Assigns the role to the user; assigning a role the user already has changes nothing.",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void assign(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId,
            @Parameter(description = "Role name", schema = @Schema(pattern = RoleName.PATTERN_REGEX)) @PathVariable
                    String roleName) {
        UserId user = new UserId(userId);
        RoleName role = new RoleName(roleName);
        roleService.assign(tenant.id(), user, role);
        log.info(
                "Assigned role '{}' to user {} in tenant '{}'",
                role.value(),
                user.value(),
                tenant.id().value());
    }

    @Audited("user.role.unassign")
    @DeleteMapping("/{roleName}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "unassignTenantUserRole",
            description = "Removes the role from the user; removing a role the user doesn't have changes nothing.",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void unassign(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId,
            @Parameter(description = "Role name", schema = @Schema(pattern = RoleName.PATTERN_REGEX)) @PathVariable
                    String roleName) {
        UserId user = new UserId(userId);
        RoleName role = new RoleName(roleName);
        roleService.unassign(tenant.id(), user, role);
        log.info(
                "Unassigned role '{}' from user {} in tenant '{}'",
                role.value(),
                user.value(),
                tenant.id().value());
    }
}
