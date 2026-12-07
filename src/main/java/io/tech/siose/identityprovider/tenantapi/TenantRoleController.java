package io.tech.siose.identityprovider.tenantapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.audit.Audited;
import io.tech.siose.identityprovider.role.RoleName;
import io.tech.siose.identityprovider.role.TenantRole;
import io.tech.siose.identityprovider.role.TenantRoleService;
import io.tech.siose.identityprovider.security.AuthenticatedTenant;
import io.tech.siose.identityprovider.tenant.Tenant;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Tenant API for a tenant's roles (plan §5.2, ADR-0008). Only roles created here exist for the tenant. */
@Tag(name = "Roles")
@RestController
@RequestMapping("/v1/tenants/{tenantId}/roles")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantRoleController {

    private static final Logger log = LoggerFactory.getLogger(TenantRoleController.class);

    private final TenantRoleService roleService;

    TenantRoleController(TenantRoleService roleService) {
        this.roleService = Objects.requireNonNull(roleService, "roleService must not be null");
    }

    @Audited("role.create")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            operationId = "createTenantRole",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ResponseEntity<RoleResponse> create(
            @AuthenticatedTenant Tenant tenant, @Valid @RequestBody CreateRoleRequest request) {
        TenantRole created = roleService.create(tenant.id(), new RoleName(request.name()), request.description());
        log.info(
                "Created role '{}' in tenant '{}'",
                created.name().value(),
                tenant.id().value());
        URI location = URI.create("/v1/tenants/" + tenant.id().value() + "/roles/"
                + created.name().value());
        return ResponseEntity.created(location).body(toRoleResponse(created));
    }

    @GetMapping
    @Operation(
            operationId = "listTenantRoles",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    RoleListResponse list(@AuthenticatedTenant Tenant tenant) {
        return toRoleListResponse(roleService.list(tenant.id()));
    }

    @GetMapping("/{roleName}")
    @Operation(
            operationId = "getTenantRole",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    RoleResponse get(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Role name", schema = @Schema(pattern = RoleName.PATTERN_REGEX)) @PathVariable
                    String roleName) {
        return toRoleResponse(roleService.get(tenant.id(), new RoleName(roleName)));
    }

    @Audited("role.delete")
    @DeleteMapping("/{roleName}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "deleteTenantRole",
            description = "Deletes the role and removes it from every user that has it.",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void delete(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Role name", schema = @Schema(pattern = RoleName.PATTERN_REGEX)) @PathVariable
                    String roleName) {
        RoleName name = new RoleName(roleName);
        roleService.delete(tenant.id(), name);
        log.info("Deleted role '{}' in tenant '{}'", name.value(), tenant.id().value());
    }

    static RoleResponse toRoleResponse(TenantRole role) {
        return new RoleResponse(role.name().value(), role.description());
    }

    static RoleListResponse toRoleListResponse(List<TenantRole> roles) {
        return new RoleListResponse(
                roles.stream().map(TenantRoleController::toRoleResponse).toList());
    }

    record CreateRoleRequest(
            @NotBlank(message = "must not be blank") String name,

            @Size(max = 255, message = "must be at most 255 characters")
            String description) {}

    record RoleResponse(String name, String description) {}

    record RoleListResponse(List<RoleResponse> roles) {}
}
