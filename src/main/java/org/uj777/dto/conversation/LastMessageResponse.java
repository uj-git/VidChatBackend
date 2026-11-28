package org.uj777.dto.conversation;

import org.uj777.entity.DeliveryStatus;

import java.time.Instant;

public record LastMessageResponse(
        String id,
        String senderPhoneNumber,
        String payload,
        Instant sentAt,
        DeliveryStatus status
) {}
