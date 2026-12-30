package com.agentforge.auth.dto;

import com.agentforge.user.dto.UserResponse;

/**
 * Token pair returned by register, login and refresh.
 * accessToken: short-lived JWT. refreshToken: opaque, rotated on every refresh.
 */
public record AuthResponse(
        UserResponse user,
        String tokenType,
        String accessToken,
        String refreshToken,
        long expiresInSeconds) {
}
