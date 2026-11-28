package org.uj777.dto.message;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

public record SocketMessage(
        String id,
        MessageType type,
        String senderPhoneNumber,
        String recipientPhoneNumber,
        String payload,
        String callId,
        Instant timestamp,
        // optional, client-generated, only meaningful on CHAT and its SENT ack -- lets the sender match the
        // server-assigned id back to its optimistic message. Omitted from JSON when null so every other frame is unchanged.
        @JsonInclude(JsonInclude.Include.NON_NULL) String clientMessageId
) {
    public SocketMessage(String id, MessageType type, String senderPhoneNumber, String recipientPhoneNumber,
                         String payload, String callId, Instant timestamp) {
        this(id, type, senderPhoneNumber, recipientPhoneNumber, payload, callId, timestamp, null);
    }
}
