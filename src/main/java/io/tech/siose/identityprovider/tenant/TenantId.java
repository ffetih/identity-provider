package io.tech.siose.identityprovider.tenant;

import java.util.Set;
import java.util.regex.Pattern;

public record TenantId(String value) {

    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])$");
    private static final Set<String> RESERVED_NAMES = Set.of("master", "platform", "admin", "system");

    public TenantId {
        if (value == null || value.isBlank()) {
            throw new InvalidTenantIdException("tenantId must not be blank");
        }
        if (!SLUG_PATTERN.matcher(value).matches()) {
            throw new InvalidTenantIdException(
                    "tenantId must be 3-63 lowercase letters, digits, or hyphens, starting and ending with a letter or digit");
        }
        if (RESERVED_NAMES.contains(value)) {
            throw new InvalidTenantIdException("tenantId '" + value + "' is reserved");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
