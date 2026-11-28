package org.uj777.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketErrorCode;
import org.uj777.dto.message.SocketMessage;

import java.io.IOException;
import java.time.Instant;

// The one place frames are serialized and written. Never throws: a failed write to one user (socket closing
// mid-send) must not abort handling of the frame that triggered it, or a scheduled task like a ring timeout.
@Slf4j
@Component
@RequiredArgsConstructor
public class SocketMessenger {

    private final WebSocketSessionRegistry sessionRegistry;
    private final ObjectMapper objectMapper;

    public boolean send(String recipientPhoneNumber, SocketMessage message) {
        try {
            return sessionRegistry.sendTo(recipientPhoneNumber, new TextMessage(objectMapper.writeValueAsString(message)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("SocketMessage must always serialize", e);
        } catch (IOException | IllegalStateException e) {
            log.warn("Failed to send {} to {}: {}", message.type(), recipientPhoneNumber, e.getMessage());
            return false;
        }
    }

    // Tells the client its frame was rejected: payload = the error code, id/callId = the offending frame's, if any.
    // Never used for blocking, which must stay indistinguishable from an unavailable recipient.
    public void sendError(String recipientPhoneNumber, SocketErrorCode code, String offendingId, String offendingCallId) {
        send(recipientPhoneNumber, new SocketMessage(
                offendingId, MessageType.ERROR, null, recipientPhoneNumber, code.name(), offendingCallId, Instant.now()));
    }

    // A frame "from" senderPhoneNumber to recipientPhoneNumber, timestamped now, with no message id.
    public boolean relay(MessageType type, String senderPhoneNumber, String recipientPhoneNumber, String payload, String callId) {
        return send(recipientPhoneNumber,
                new SocketMessage(null, type, senderPhoneNumber, recipientPhoneNumber, payload, callId, Instant.now()));
    }
}
