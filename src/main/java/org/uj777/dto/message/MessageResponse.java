package org.uj777.dto.message;

import org.uj777.entity.DeliveryStatus;

import java.time.Instant;

public record MessageResponse(
        String id,
        String senderPhoneNumber,
        String recipientPhoneNumber,
        MessageType type,
        String payload,
        Instant sentAt,
        DeliveryStatus status
) {}
