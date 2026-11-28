package org.uj777.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.uj777.dto.message.SocketMessage;
import org.uj777.service.PresenceService;

// Connection lifecycle and frame dispatch. Chat and call logic live in ChatMessageRouter and CallSignalingRouter.
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private final WebSocketSessionRegistry sessionRegistry;
    private final ChatMessageRouter chatRouter;
    private final CallSignalingRouter callRouter;
    private final PresenceService presenceService;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String phoneNumber = phoneNumberOf(session);
        sessionRegistry.register(phoneNumber, session);
        presenceService.markOnline(phoneNumber);
        log.info("Connection established: {} for {}", session.getId(), phoneNumber);
        chatRouter.deliverPending(phoneNumber);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String senderPhoneNumber = phoneNumberOf(session);

        SocketMessage incoming;
        try {
            incoming = objectMapper.readValue(message.getPayload(), SocketMessage.class);
        } catch (JsonProcessingException e) {
            log.info("Malformed frame from {}: {}", senderPhoneNumber, e.getOriginalMessage());
            return;
        }

        if (incoming.type() == null) {
            log.info("Rejected frame from {}: missing type", senderPhoneNumber);
            return;
        }

        switch (incoming.type()) {
            case CHAT -> chatRouter.handleChat(senderPhoneNumber, incoming);
            case TYPING -> chatRouter.handleTyping(senderPhoneNumber, incoming);
            case SEEN -> chatRouter.handleSeen(senderPhoneNumber, incoming);
            // DELIVERED/SENT are server-generated only (they assert what the server did) — never accepted from a client
            case DELIVERED, SENT -> log.info("Rejected {} from {}: server-generated only", incoming.type(), senderPhoneNumber);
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

    private String phoneNumberOf(WebSocketSession session) {
        return (String) session.getAttributes().get("phoneNumber");
    }
}
