package io.tech.siose.identityprovider.user;

public record UserId(String value) {

    public UserId {
        if (value == null || value.isBlank()) {
            throw new InvalidUserException("userId", "userId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
