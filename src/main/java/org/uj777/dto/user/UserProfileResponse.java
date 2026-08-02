package org.uj777.dto.user;

import java.time.LocalDateTime;

public record UserProfileResponse(
        Long id,
        String phoneNumber,
        String email,
        String username,
        String displayName,
        LocalDateTime createdAt
) {}