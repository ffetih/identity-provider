package io.tech.siose.identityprovider.user;

import io.tech.siose.identityprovider.shared.ResourceConflictException;

public class UserAlreadyExistsException extends ResourceConflictException {

    public UserAlreadyExistsException(String username) {
        super(
                "user-already-exists",
                "User Already Exists",
                "A user with username '" + username + "' or the same email already exists");
    }
}
