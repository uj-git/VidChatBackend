package org.uj777.dto.contact;

import java.time.LocalDateTime;

public record ContactResponse(
        Long contactId,
        Long userId,
        String username,
        String displayName,
        String phoneNumber,
        String nickname,
        Boolean blocked,
        Boolean favorite,
        LocalDateTime addedAt
) {}