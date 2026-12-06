package io.tech.siose.identityprovider.client;

import java.util.regex.Pattern;

public record ClientId(String value) {

    public static final String PROTECTED_MANAGEMENT_CLIENT = "tenant-management";
    public static final String SLUG_REGEX = "^[a-z0-9](?:[a-z0-9._-]{1,61}[a-z0-9])$";

    private static final Pattern SLUG_PATTERN = Pattern.compile(SLUG_REGEX);

    public ClientId {
        if (value == null || value.isBlank()) {
            throw new InvalidClientIdException("clientId must not be blank");
        }
        if (!SLUG_PATTERN.matcher(value).matches()) {
            throw new InvalidClientIdException(
                    "clientId must be 3-63 lowercase letters, digits, dots, underscores, or hyphens, starting and ending with a letter or digit");
        }
    }

    public boolean isProtectedManagementClient() {
        return PROTECTED_MANAGEMENT_CLIENT.equals(value);
    }

    public static boolean isProtectedManagementClient(String clientId) {
        return PROTECTED_MANAGEMENT_CLIENT.equals(clientId);
    }

    @Override
    public String toString() {
        return value;
    }
}
