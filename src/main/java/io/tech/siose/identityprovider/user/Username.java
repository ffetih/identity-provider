package io.tech.siose.identityprovider.user;

import java.util.regex.Pattern;

public record Username(String value) {

    public static final String PATTERN_REGEX = "^[a-z0-9](?:[a-z0-9._@-]{1,62}[a-z0-9])$";
    private static final Pattern PATTERN = Pattern.compile(PATTERN_REGEX);

    public Username {
        if (value == null || value.isBlank()) {
            throw new InvalidUserException("username", "username must not be blank");
        }
        if (!PATTERN.matcher(value).matches()) {
            throw new InvalidUserException(
                    "username",
                    "username must be 3-64 lowercase letters, digits, dots, underscores, '@', or hyphens, starting and ending with a letter or digit");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
