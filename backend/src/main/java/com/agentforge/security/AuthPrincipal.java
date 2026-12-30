package com.agentforge.security;

import java.util.UUID;

/**
 * Authenticated caller, built from the JWT subject and the current user record.
 */
public record AuthPrincipal(UUID id, String email, String displayName) {
}
