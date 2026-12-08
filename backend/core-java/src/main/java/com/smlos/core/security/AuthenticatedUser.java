package com.smlos.core.security;

import java.time.Instant;

public record AuthenticatedUser(
        Long userId,
        String username,
        String role,
        Long sessionId,
        String jti,
        Instant expiresAt
) {
}
