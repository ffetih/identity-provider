package io.tech.siose.identityprovider.role;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Name of a tenant role (ADR-0008). Keycloak's built-in realm roles are reserved, so a tenant role
 * can never be mistaken for one.
 */
public record RoleName(String value) {

    public static final String PATTERN_REGEX = "^[a-z][a-z0-9._:-]{0,62}[a-z0-9]$";
    private static final Pattern PATTERN = Pattern.compile(PATTERN_REGEX);

    /** Built-in realm roles every Keycloak realm has. */
    public static final Set<String> RESERVED_NAMES = Set.of("offline_access", "uma_authorization");

    /** Prefix of the default composite role Keycloak gives every new user ({@code default-roles-<realm>}). */
    public static final String RESERVED_PREFIX = "default-roles-";

    public RoleName {
        if (value == null || value.isBlank()) {
            throw new InvalidRoleException("name", "role name must not be blank");
        }
        if (!PATTERN.matcher(value).matches()) {
            throw new InvalidRoleException(
                    "name",
                    "role name must be 2-64 lowercase letters, digits, dots, underscores, colons, or hyphens, starting with a letter and ending with a letter or digit");
        }
        if (RESERVED_NAMES.contains(value) || value.startsWith(RESERVED_PREFIX)) {
            throw new InvalidRoleException("name", "role name '" + value + "' is reserved");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
