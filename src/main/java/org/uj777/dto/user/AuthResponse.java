package org.uj777.dto.user;

public record AuthResponse(
        String token,
        Long userId,
        String phoneNumber,
        boolean profileComplete
) {}