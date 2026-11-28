package org.uj777.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.uj777.dto.message.SocketErrorCode;
import org.uj777.dto.message.SocketMessage;
import org.uj777.service.PresenceService;

// Connection lifecycle and frame dispatch. Chat and call logic live in ChatMessageRouter and CallSignalingRouter.
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private final WebSocketSessionRegistry sessionRegistry;
    private final SocketMessenger messenger;
    private final ChatMessageRouter chatRouter;
    private final CallSignalingRouter callRouter;
    private final PresenceService presenceService;
    private final ObjectMapper objectMapper;

    @Value("${websocket.max-payload-length:65536}")
    private int maxPayloadLength;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String phoneNumber = phoneNumberOf(session);
        sessionRegistry.register(phoneNumber, session);
        presenceService.markOnline(phoneNumber);
        log.info("Connection established: {} for {}", session.getId(), phoneNumber);
        callRouter.replayRinging(phoneNumber);
        chatRouter.deliverPending(phoneNumber);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String senderPhoneNumber = phoneNumberOf(session);

        // parsed in two steps so that a frame with a bad field can still be answered with its own id/callId
        JsonNode tree;
        try {
            tree = objectMapper.readTree(message.getPayload());
        } catch (JsonProcessingException e) {
            reject(senderPhoneNumber, SocketErrorCode.MALFORMED_FRAME, null, null, "not JSON");
            return;
        }
        if (tree == null || !tree.isObject()) {
            reject(senderPhoneNumber, SocketErrorCode.MALFORMED_FRAME, null, null, "not a JSON object");
            return;
        }
        String id = tree.path("id").isTextual() ? tree.get("id").asText() : null;
        String callId = tree.path("callId").isTextual() ? tree.get("callId").asText() : null;

        SocketMessage incoming;
        try {
            incoming = objectMapper.treeToValue(tree, SocketMessage.class);
        } catch (JsonProcessingException e) {
            boolean badType = e instanceof InvalidFormatException ife && !ife.getPath().isEmpty()
                    && "type".equals(ife.getPath().get(0).getFieldName());
            reject(senderPhoneNumber, badType ? SocketErrorCode.UNKNOWN_TYPE : SocketErrorCode.MALFORMED_FRAME, id, callId, e.getOriginalMessage());
            return;
        }

        if (incoming.type() == null) {
            reject(senderPhoneNumber, SocketErrorCode.UNKNOWN_TYPE, id, callId, "missing type");
            return;
        }
        if (incoming.payload() != null && incoming.payload().length() > maxPayloadLength) {
            reject(senderPhoneNumber, SocketErrorCode.PAYLOAD_TOO_LARGE, id, callId,
                    incoming.payload().length() + " chars > " + maxPayloadLength);
            return;
        }

        switch (incoming.type()) {
            case CHAT -> chatRouter.handleChat(senderPhoneNumber, incoming);
            case TYPING -> chatRouter.handleTyping(senderPhoneNumber, incoming);
            case SEEN -> chatRouter.handleSeen(senderPhoneNumber, incoming);
            // DELIVERED/SENT are server-generated only (they assert what the server did) — never accepted from a client
            case DELIVERED, SENT, ERROR -> reject(senderPhoneNumber, SocketErrorCode.SERVER_GENERATED_ONLY, id, callId, incoming.type().name());
            case CALL_REQUEST -> callRouter.handleCallRequest(senderPhoneNumber, incoming);
            case CALL_ACCEPT -> callRouter.handleCallAccept(senderPhoneNumber, incoming);
            case CALL_REJECT -> callRouter.handleCallReject(senderPhoneNumber, incoming);
            case OFFER, ANSWER, ICE_CANDIDATE -> callRouter.handleSignalRelay(senderPhoneNumber, incoming);
            case CALL_END -> callRouter.handleCallEnd(senderPhoneNumber, incoming);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String phoneNumber = phoneNumberOf(session);
        // false when this user already reconnected on a newer socket: that socket owns presence and calls now,
        // so closing this stale one must not mark them offline or end their calls
        if (!sessionRegistry.remove(phoneNumber, session)) {
            log.info("Stale connection closed for {} (a newer session is registered)", phoneNumber);
            return;
        }
        presenceService.markOffline(phoneNumber);
        callRouter.handleDisconnect(phoneNumber);
        log.info("Connection closed for {} ({})", phoneNumber, status);
    }

    private void reject(String phoneNumber, SocketErrorCode code, String id, String callId, String detail) {
        log.info("Rejected frame from {}: {} ({})", phoneNumber, code, detail);
        messenger.sendError(phoneNumber, code, id, callId);
    }

    private String phoneNumberOf(WebSocketSession session) {
        return (String) session.getAttributes().get("phoneNumber");
    }
}
