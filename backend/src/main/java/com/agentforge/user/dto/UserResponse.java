package com.agentforge.user.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.user.User;

/**
 * Public user view. Never includes the password hash.
 */
public record UserResponse(UUID id, String email, String displayName, boolean enabled, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(
                user.getId(),
                user.getEmail(),
                user.getDisplayName(),
                user.isEnabled(),
                user.getCreatedAt());
    }
}
