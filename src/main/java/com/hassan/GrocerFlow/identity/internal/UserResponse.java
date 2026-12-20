package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.identity.Role;

import java.time.Instant;

public record UserResponse(
    Long id,
    String email,
    String username,
    String fullName,
    Role role,
    Instant createdAt
) {
    static UserResponse from(User user) {
        return new UserResponse(
            user.getId(),
            user.getEmail(),
            user.getUsername(),
            user.getFullName(),
            user.getRole(),
            user.getCreatedAt()
        );
    }
}
