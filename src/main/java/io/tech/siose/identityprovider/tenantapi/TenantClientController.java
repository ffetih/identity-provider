package io.tech.siose.identityprovider.tenantapi;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.tech.siose.identityprovider.audit.Audited;
import io.tech.siose.identityprovider.client.ClientId;
import io.tech.siose.identityprovider.client.ClientSecret;
import io.tech.siose.identityprovider.client.CreatedTenantClient;
import io.tech.siose.identityprovider.client.InvalidRedirectUriException;
import io.tech.siose.identityprovider.client.RedirectUri;
import io.tech.siose.identityprovider.client.TenantClient;
import io.tech.siose.identityprovider.client.TenantClientService;
import io.tech.siose.identityprovider.client.TenantClientType;
import io.tech.siose.identityprovider.security.AuthenticatedTenant;
import io.tech.siose.identityprovider.tenant.Tenant;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Clients")
@RestController
@RequestMapping("/v1/tenants/{tenantId}/clients")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class TenantClientController {

    private static final Logger log = LoggerFactory.getLogger(TenantClientController.class);

    private static final String REDIRECT_URIS = "redirectUris";
    private static final String POST_LOGOUT_REDIRECT_URIS = "postLogoutRedirectUris";

    private final TenantClientService clientService;

    TenantClientController(TenantClientService clientService) {
        this.clientService = Objects.requireNonNull(clientService, "clientService must not be null");
    }

    @Audited("client.create")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            operationId = "createTenantClient",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ResponseEntity<CreatedClientResponse> create(
            @AuthenticatedTenant Tenant tenant, @Valid @RequestBody CreateClientRequest request) {
        List<RedirectUri> redirectUris = parseUris(request.redirectUris(), REDIRECT_URIS);
        List<RedirectUri> postLogoutRedirectUris =
                parseUris(request.postLogoutRedirectUris(), POST_LOGOUT_REDIRECT_URIS);
        CreatedTenantClient created = clientService.create(
                tenant.id(),
                new ClientId(request.clientId()),
                request.displayName(),
                request.type(),
                redirectUris,
                postLogoutRedirectUris);

        TenantClient client = created.client();
        log.info(
                "Created OIDC client '{}' (type={}) in tenant '{}'",
                client.clientId().value(),
                client.type(),
                tenant.id().value());

        CreatedClientResponse body = new CreatedClientResponse(
                client.clientId().value(),
                client.displayName(),
                client.type(),
                client.enabled(),
                values(client.redirectUris()),
                values(client.postLogoutRedirectUris()),
                created.clientSecret());
        URI location = URI.create("/v1/tenants/" + tenant.id().value() + "/clients/"
                + client.clientId().value());
        return ResponseEntity.created(location).body(body);
    }

    @GetMapping
    @Operation(
            operationId = "listTenantClients",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ClientListResponse list(@AuthenticatedTenant Tenant tenant) {
        List<ClientResponse> clients = clientService.list(tenant.id()).stream()
                .map(TenantClientController::toClientResponse)
                .toList();
        return new ClientListResponse(clients);
    }

    @GetMapping("/{clientId}")
    @Operation(
            operationId = "getTenantClient",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ClientResponse get(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Client identifier", schema = @Schema(pattern = ClientId.SLUG_REGEX)) @PathVariable
                    String clientId) {
        return toClientResponse(clientService.get(tenant.id(), new ClientId(clientId)));
    }

    @Audited("client.update")
    @PutMapping("/{clientId}")
    @Operation(
            operationId = "updateTenantClient",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ClientResponse update(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Client identifier", schema = @Schema(pattern = ClientId.SLUG_REGEX)) @PathVariable
                    String clientId,
            @Valid @RequestBody UpdateClientRequest request) {
        List<RedirectUri> redirectUris = parseUris(request.redirectUris(), REDIRECT_URIS);
        List<RedirectUri> postLogoutRedirectUris =
                parseUris(request.postLogoutRedirectUris(), POST_LOGOUT_REDIRECT_URIS);
        TenantClient updated = clientService.update(
                tenant.id(),
                new ClientId(clientId),
                request.displayName(),
                request.enabled(),
                redirectUris,
                postLogoutRedirectUris);
        log.info(
                "Updated OIDC client '{}' (enabled={}) in tenant '{}'",
                updated.clientId().value(),
                updated.enabled(),
                tenant.id().value());
        return toClientResponse(updated);
    }

    @Audited("client.delete")
    @DeleteMapping("/{clientId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "deleteTenantClient",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    void delete(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Client identifier", schema = @Schema(pattern = ClientId.SLUG_REGEX)) @PathVariable
                    String clientId) {
        ClientId id = new ClientId(clientId);
        clientService.delete(tenant.id(), id);
        log.info(
                "Deleted OIDC client '{}' in tenant '{}'",
                id.value(),
                tenant.id().value());
    }

    @Audited("client.secret.rotate")
    @PostMapping("/{clientId}/credentials/rotate")
    @Operation(
            operationId = "rotateTenantClientSecret",
            parameters =
                    @Parameter(
                            name = "tenantId",
                            in = ParameterIn.PATH,
                            required = true,
                            description = "Tenant identifier",
                            schema = @Schema(type = "string")))
    ClientSecretResponse rotateSecret(
            @AuthenticatedTenant Tenant tenant,
            @Parameter(description = "Client identifier", schema = @Schema(pattern = ClientId.SLUG_REGEX)) @PathVariable
                    String clientId) {
        ClientSecret rotated = clientService.rotateSecret(tenant.id(), new ClientId(clientId));
        log.info(
                "Rotated secret for OIDC client '{}' in tenant '{}'",
                rotated.clientId().value(),
                tenant.id().value());
        return new ClientSecretResponse(rotated.clientId().value(), rotated.clientSecret());
    }

    // Reports a bad URI against the request field it came from, so a 400 names the right field.
    private static List<RedirectUri> parseUris(List<String> raw, String field) {
        if (raw == null) {
            return List.of();
        }
        try {
            return raw.stream().map(RedirectUri::new).toList();
        } catch (InvalidRedirectUriException ex) {
            throw new InvalidRedirectUriException(field, ex.getMessage(), ex);
        }
    }

    private static List<String> values(List<RedirectUri> uris) {
        return uris.stream().map(RedirectUri::value).toList();
    }

    private static ClientResponse toClientResponse(TenantClient client) {
        return new ClientResponse(
                client.clientId().value(),
                client.displayName(),
                client.type(),
                client.enabled(),
                values(client.redirectUris()),
                values(client.postLogoutRedirectUris()));
    }

    record CreateClientRequest(
            @NotBlank(message = "must not be blank") String clientId,
            @NotBlank(message = "must not be blank") String displayName,
            @NotNull(message = "must not be null") TenantClientType type,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris) {}

    record UpdateClientRequest(
            @NotBlank(message = "must not be blank") String displayName,
            @NotNull(message = "must not be null") Boolean enabled,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreatedClientResponse(
            String clientId,
            String displayName,
            TenantClientType type,
            boolean enabled,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris,
            String clientSecret) {}

    record ClientResponse(
            String clientId,
            String displayName,
            TenantClientType type,
            boolean enabled,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris) {}

    record ClientListResponse(List<ClientResponse> clients) {}

    record ClientSecretResponse(String clientId, String clientSecret) {}
}
