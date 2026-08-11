package org.uj777.dto.presence;

import java.time.Instant;

public record PresenceResponse(
        String phoneNumber,
        boolean online,
        Instant lastSeenAt
) {}
