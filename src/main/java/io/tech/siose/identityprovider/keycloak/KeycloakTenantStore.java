package io.tech.siose.identityprovider.keycloak;

import io.tech.siose.identityprovider.tenant.InvalidTenantIdException;
import io.tech.siose.identityprovider.tenant.ManagementCredential;
import io.tech.siose.identityprovider.tenant.Tenant;
import io.tech.siose.identityprovider.tenant.TenantId;
import io.tech.siose.identityprovider.tenant.TenantStatus;
import io.tech.siose.identityprovider.tenant.TenantStore;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link TenantStore} backed by Keycloak realms (ADR-0004, ADR-0005).
 */
class KeycloakTenantStore implements TenantStore {

    static final String ATTR_TENANT = "identity-provider.tenant";
    static final String ATTR_CREATED_AT = "identity-provider.created-at";
    static final String ATTR_STATE = "identity-provider.state";
    static final String MANAGEMENT_CLIENT_ID = "tenant-management";
    static final String AUDIENCE_MAPPER_NAME = "tenant-api-audience";
    static final String TENANT_API_AUDIENCE = "identity-provider-tenant-api";
    static final int ACCESS_TOKEN_LIFESPAN_SECONDS = 300;
    static final String LOGIN_THEME = "identity-provider";

    private static final Logger log = LoggerFactory.getLogger(KeycloakTenantStore.class);
    private static final int SECRET_BYTES = 32;

    private final KeycloakAdminApi adminApi;
    private final SecureRandom secureRandom = new SecureRandom();

    KeycloakTenantStore(KeycloakAdminApi adminApi) {
        this.adminApi = Objects.requireNonNull(adminApi, "adminApi must not be null");
    }

    @Override
    public Optional<Tenant> find(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        return adminApi.findRealm(id.value())
                .filter(realm -> "true".equals(realm.attributes().get(ATTR_TENANT)))
                .map(realm -> toTenant(id, realm));
    }

    @Override
    public List<Tenant> findAll() {
        return adminApi.listRealms().stream()
                .filter(realm -> "true".equals(realm.attributes().get(ATTR_TENANT)))
                .flatMap(realm -> toTenantOrSkip(realm).stream())
                .toList();
    }

    @Override
    public void createProvisioning(TenantId id, String displayName, Instant createdAt) {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");

        adminApi.createRealm(
                id.value(),
                displayName,
                false,
                Map.of(
                        ATTR_TENANT,
                        "true",
                        ATTR_CREATED_AT,
                        createdAt.toString(),
                        ATTR_STATE,
                        TenantStatus.STATE_PROVISIONING));
    }

    @Override
    public ManagementCredential configure(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        adminApi.updateRealmPolicies(id.value(), true, ACCESS_TOKEN_LIFESPAN_SECONDS, LOGIN_THEME);
        return ensureManagementClient(id, generateSecret());
    }

    @Override
    public void markReady(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        RealmRepresentation current = adminApi.findRealm(id.value())
                .orElseThrow(() -> new KeycloakAdminException("Realm '" + id + "' not found when marking ready"));
        Map<String, String> attributes = new HashMap<>(current.attributes());
        attributes.put(ATTR_STATE, TenantStatus.STATE_READY);
        adminApi.updateRealm(id.value(), true, attributes);
    }

    @Override
    public void setEnabled(TenantId id, boolean enabled) {
        Objects.requireNonNull(id, "id must not be null");
        adminApi.updateRealmEnabled(id.value(), enabled);
    }

    @Override
    public ManagementCredential rotateManagementSecret(TenantId id) {
        Objects.requireNonNull(id, "id must not be null");
        return ensureManagementClient(id, generateSecret());
    }

    private ManagementCredential ensureManagementClient(TenantId id, String secret) {
        adminApi.ensureServiceAccountClient(id.value(), MANAGEMENT_CLIENT_ID, secret);
        adminApi.ensureAudienceMapper(id.value(), MANAGEMENT_CLIENT_ID, AUDIENCE_MAPPER_NAME, TENANT_API_AUDIENCE);
        return new ManagementCredential(MANAGEMENT_CLIENT_ID, secret);
    }

    private Optional<Tenant> toTenantOrSkip(RealmRepresentation realm) {
        try {
            return Optional.of(toTenant(new TenantId(realm.realm()), realm));
        } catch (InvalidTenantIdException | KeycloakAdminException ex) {
            log.warn("Skipping malformed tenant realm '{}': {}", realm.realm(), ex.getMessage());
            return Optional.empty();
        }
    }

    private Tenant toTenant(TenantId id, RealmRepresentation realm) {
        String displayName =
                (realm.displayName() == null || realm.displayName().isBlank()) ? id.value() : realm.displayName();
        TenantStatus status =
                TenantStatus.from(realm.enabled(), realm.attributes().get(ATTR_STATE));
        Instant createdAt = parseCreatedAt(id, realm.attributes().get(ATTR_CREATED_AT));
        return new Tenant(id, displayName, status, createdAt);
    }

    private Instant parseCreatedAt(TenantId id, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new KeycloakAdminException("Missing '" + ATTR_CREATED_AT + "' attribute on realm '" + id + "'");
        }
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException ex) {
            throw new KeycloakAdminException("Invalid '" + ATTR_CREATED_AT + "' attribute on realm '" + id + "'", ex);
        }
    }

    private String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
