package org.uj777.dto.message;

import java.time.Instant;

public record SocketMessage(
        String id,
        MessageType type,
        String senderPhoneNumber,
        String recipientPhoneNumber,
        String payload,
        String callId,
        Instant timestamp
) {}
