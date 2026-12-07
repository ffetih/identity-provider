package io.tech.siose.identityprovider.tenantapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.audit.Audited;
import io.tech.siose.identityprovider.security.AuthenticatedTenant;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.user.TenantUser;
import io.tech.siose.identityprovider.user.TenantUserService;
import io.tech.siose.identityprovider.user.UserId;
import io.tech.siose.identityprovider.user.Username;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant API for a tenant's end users (plan §5.2, ADR-0007). Every password set here is temporary
 * (plan §4.4), is never returned, and is never logged (I10). Logs carry user IDs and usernames, never
 * emails or names.
 */
@Tag(name = "Users")
@RestController
@RequestMapping("/v1/tenants/{tenantId}/users")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantUserController {

    private static final Logger log = LoggerFactory.getLogger(TenantUserController.class);

    private final TenantUserService userService;

    TenantUserController(TenantUserService userService) {
        this.userService = Objects.requireNonNull(userService, "userService must not be null");
    }

    @Audited("user.create")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            operationId = "createTenantUser",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ResponseEntity<UserResponse> create(
            @AuthenticatedTenant Tenant tenant, @Valid @RequestBody CreateUserRequest request) {
        TenantUser created = userService.create(
                tenant.id(),
                new Username(request.username()),
                request.email(),
                request.firstName(),
                request.lastName(),
                request.temporaryPassword());
        log.info(
                "Created user '{}' ({}) in tenant '{}'",
                created.username().value(),
                created.id().value(),
                tenant.id().value());
        URI location = URI.create(
                "/v1/tenants/" + tenant.id().value() + "/users/" + created.id().value());
        return ResponseEntity.created(location).body(toUserResponse(created));
    }

    @GetMapping
    @Operation(
            operationId = "listTenantUsers",
            parameters = {
                @Parameter(
                        name = "tenantId",
                        in = ParameterIn.PATH,
                        required = true,
                        description = "Tenant identifier",
                        schema = @Schema(type = "string")),
                @Parameter(
                        name = "search",
                        in = ParameterIn.QUERY,
                        description = "Matches username, email, first name or last name",
                        schema = @Schema(type = "string"))
            })
    UserListResponse list(@AuthenticatedTenant Tenant tenant, @RequestParam(required = false) String search) {
        List<UserResponse> users = userService.list(tenant.id(), search).stream()
                .map(TenantUserController::toUserResponse)
                .toList();
        return new UserListResponse(users);
    }

    @GetMapping("/{userId}")
    @Operation(
            operationId = "getTenantUser",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    UserResponse get(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId) {
        return toUserResponse(userService.get(tenant.id(), new UserId(userId)));
    }

    @Audited("user.update")
    @PutMapping("/{userId}")
    @Operation(
            operationId = "updateTenantUser",
            description = "Updates the profile and the enabled flag. Omitted or blank profile fields keep their "
                    + "current value.",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    UserResponse update(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId,
            @Valid @RequestBody UpdateUserRequest request) {
        TenantUser updated = userService.update(
                tenant.id(),
                new UserId(userId),
                request.email(),
                request.firstName(),
                request.lastName(),
                request.enabled());
        log.info(
                "Updated user '{}' ({}, enabled={}) in tenant '{}'",
                updated.username().value(),
                updated.id().value(),
                updated.enabled(),
                tenant.id().value());
        return toUserResponse(updated);
    }

    @Audited("user.password.set")
    @PutMapping("/{userId}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "setTenantUserTemporaryPassword",
            description = "Sets a temporary password; the user must change it at the next sign-in.",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void setTemporaryPassword(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId,
            @Valid @RequestBody SetTemporaryPasswordRequest request) {
        UserId id = new UserId(userId);
        userService.setTemporaryPassword(tenant.id(), id, request.temporaryPassword());
        log.info(
                "Set a temporary password for user {} in tenant '{}'",
                id.value(),
                tenant.id().value());
    }

    @Audited("user.delete")
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "deleteTenantUser",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void delete(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "User identifier") @PathVariable String userId) {
        UserId id = new UserId(userId);
        userService.delete(tenant.id(), id);
        log.info("Deleted user {} in tenant '{}'", id.value(), tenant.id().value());
    }

    private static UserResponse toUserResponse(TenantUser user) {
        return new UserResponse(
                user.id().value(),
                user.username().value(),
                user.email(),
                user.firstName(),
                user.lastName(),
                user.enabled(),
                user.passwordChangeRequired());
    }

    record CreateUserRequest(
            @NotBlank(message = "must not be blank") String username,

            @Email(message = "must be a well-formed email address")
            @Size(max = 254, message = "must be at most 254 characters")
            String email,

            @Size(max = 255, message = "must be at most 255 characters")
            String firstName,

            @Size(max = 255, message = "must be at most 255 characters")
            String lastName,

            @NotBlank(message = "must not be blank") String temporaryPassword) {

        @Override
        public String toString() {
            return "CreateUserRequest[username=" + username + ", temporaryPassword=***]";
        }
    }

    record UpdateUserRequest(
            @Email(message = "must be a well-formed email address")
            @Size(max = 254, message = "must be at most 254 characters")
            String email,

            @Size(max = 255, message = "must be at most 255 characters")
            String firstName,

            @Size(max = 255, message = "must be at most 255 characters")
            String lastName,

            @NotNull(message = "must not be null") Boolean enabled) {}

    record SetTemporaryPasswordRequest(
            @NotBlank(message = "must not be blank") String temporaryPassword) {

        @Override
        public String toString() {
            return "SetTemporaryPasswordRequest[temporaryPassword=***]";
        }
    }

    record UserResponse(
            String id,
            String username,
            String email,
            String firstName,
            String lastName,
            boolean enabled,
            boolean passwordChangeRequired) {}

    record UserListResponse(List<UserResponse> users) {}
}
