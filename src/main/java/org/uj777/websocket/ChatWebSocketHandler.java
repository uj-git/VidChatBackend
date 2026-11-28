package org.uj777.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.Message;
import org.uj777.service.ContactService;
import org.uj777.service.MessageService;
import org.uj777.service.PresenceService;
import org.uj777.service.PushNotificationService;

import java.time.Instant;

@Slf4j
@Component
@RequiredArgsConstructor
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private final WebSocketSessionRegistry sessionRegistry;
    private final SocketMessenger messenger;
    private final CallSignalingRouter callRouter;
    private final MessageService messageService;
    private final PresenceService presenceService;
    private final PushNotificationService pushNotificationService;
    private final ContactService contactService;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String phoneNumber = phoneNumberOf(session);
        sessionRegistry.register(phoneNumber, session);
        presenceService.markOnline(phoneNumber);
        log.info("Connection established: {} for {}", session.getId(), phoneNumber);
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
            case CHAT -> handleChat(senderPhoneNumber, incoming);
            case TYPING -> handleTyping(senderPhoneNumber, incoming);
            case SEEN -> handleSeen(senderPhoneNumber, incoming);
            // DELIVERED/SENT are server-generated only (they assert what the server did) — never accepted from a client
            case DELIVERED, SENT -> log.info("Rejected {} from {}: server-generated only", incoming.type(), senderPhoneNumber);
            case CALL_REQUEST -> callRouter.handleCallRequest(senderPhoneNumber, incoming);
            case CALL_ACCEPT -> callRouter.handleCallAccept(senderPhoneNumber, incoming);
            case CALL_REJECT -> callRouter.handleCallReject(senderPhoneNumber, incoming);
            case OFFER, ANSWER, ICE_CANDIDATE -> callRouter.handleSignalRelay(senderPhoneNumber, incoming);
            case CALL_END -> callRouter.handleCallEnd(senderPhoneNumber, incoming);
        }
    }

    private void handleChat(String senderPhoneNumber, SocketMessage incoming) {
        String recipientPhoneNumber = incoming.recipientPhoneNumber();
        if (recipientPhoneNumber == null) {
            log.info("Rejected CHAT from {}: missing recipientPhoneNumber", senderPhoneNumber);
            return;
        }

        if (contactService.isBlockedBy(recipientPhoneNumber, senderPhoneNumber)) {
            // Blocked: nothing persisted, routed or pushed. The sender still gets its SENT ack, exactly as for an
            // offline recipient (one tick that never becomes two), so blocking is not observable from their side.
            messenger.send(senderPhoneNumber, new SocketMessage(
                    new ObjectId().toHexString(), MessageType.SENT, senderPhoneNumber, recipientPhoneNumber,
                    null, null, Instant.now(), incoming.clientMessageId()));
            log.info("Dropped CHAT from {}: blocked by recipient", senderPhoneNumber);
            return;
        }

        Message saved = messageService.saveMessage(new SocketMessage(
                null, incoming.type(), senderPhoneNumber, recipientPhoneNumber, incoming.payload(), null, Instant.now()
        ));

        // SENT goes back to the sender before anything is routed, so it learns the persisted id (keyed to its own
        // clientMessageId) before any DELIVERED/SEEN for that id can arrive -- whether or not the recipient is online
        messenger.send(senderPhoneNumber, new SocketMessage(
                saved.getId(), MessageType.SENT, senderPhoneNumber, recipientPhoneNumber,
                null, null, saved.getSentAt(), incoming.clientMessageId()));

        boolean delivered = messenger.send(recipientPhoneNumber, new SocketMessage(
                saved.getId(), saved.getType(), saved.getSenderPhoneNumber(), saved.getRecipientPhoneNumber(),
                saved.getPayload(), null, saved.getSentAt()));
        log.debug("{} CHAT from {} to {}", delivered ? "Routed" : "Recipient offline, stored", senderPhoneNumber, recipientPhoneNumber);

        if (delivered) {
            messageService.markDelivered(saved.getId());
            messenger.send(senderPhoneNumber, new SocketMessage(
                    saved.getId(), MessageType.DELIVERED, recipientPhoneNumber, senderPhoneNumber, null, null, Instant.now()));
        } else {
            pushNotificationService.notifyIncomingMessage(recipientPhoneNumber, senderPhoneNumber);
        }
    }

    private void handleTyping(String senderPhoneNumber, SocketMessage incoming) {
        String recipientPhoneNumber = incoming.recipientPhoneNumber();
        if (recipientPhoneNumber == null) {
            log.info("Rejected TYPING from {}: missing recipientPhoneNumber", senderPhoneNumber);
            return;
        }
        if (contactService.isBlockedBy(recipientPhoneNumber, senderPhoneNumber)) {
            log.debug("Dropped TYPING from {}: blocked by recipient", senderPhoneNumber);
            return;
        }
        messenger.relay(MessageType.TYPING, senderPhoneNumber, recipientPhoneNumber, incoming.payload(), null);
    }

    private void handleSeen(String viewerPhoneNumber, SocketMessage incoming) {
        if (incoming.id() == null) {
            log.info("Rejected SEEN from {}: missing message id", viewerPhoneNumber);
            return;
        }

        Message updated;
        try {
            // markSeen verifies viewerPhoneNumber is the message's actual recipient before mutating it
            updated = messageService.markSeen(incoming.id(), viewerPhoneNumber);
        } catch (IllegalArgumentException e) {
            log.info("Rejected SEEN from {} for message {}: {}", viewerPhoneNumber, incoming.id(), e.getMessage());
            return;
        }

        // routed to the message's actual original sender, not whatever recipientPhoneNumber the client supplied
        messenger.send(updated.getSenderPhoneNumber(), new SocketMessage(
                updated.getId(), MessageType.SEEN, viewerPhoneNumber, updated.getSenderPhoneNumber(), null, null, Instant.now()));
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
