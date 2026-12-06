package io.tech.siose.identityprovider.user;

import io.tech.siose.identityprovider.shared.ResourceNotFoundException;

public class UserNotFoundException extends ResourceNotFoundException {

    public UserNotFoundException(String userId) {
        super("user-not-found", "User Not Found", "User '" + userId + "' was not found");
    }
}
