package org.uj777.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.bson.types.ObjectId;
import org.uj777.entity.Message;
import org.uj777.service.ContactService;
import org.uj777.service.MessageService;
import org.uj777.service.PresenceService;
import org.uj777.service.PushNotificationService;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private final WebSocketSessionRegistry sessionRegistry;
    private final MessageService messageService;
    private final PresenceService presenceService;
    private final CallRegistry callRegistry;
    private final PushNotificationService pushNotificationService;
    private final ContactService contactService;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String phoneNumber = (String) session.getAttributes().get("phoneNumber");
        sessionRegistry.register(phoneNumber, session);
        presenceService.markOnline(phoneNumber);
        print("New connection established: " + session.getId() + " — user: " + phoneNumber);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        String senderPhoneNumber = (String) session.getAttributes().get("phoneNumber");

        SocketMessage incoming;
        try {
            incoming = objectMapper.readValue(message.getPayload(), SocketMessage.class);
        } catch (JsonProcessingException e) {
            print("Malformed message from " + senderPhoneNumber + ": " + e.getMessage());
            return;
        }

        if (incoming.type() == null || incoming.recipientPhoneNumber() == null) {
            print("Rejected message from " + senderPhoneNumber + " — missing type or recipientPhoneNumber");
            return;
        }

        switch (incoming.type()) {
            case CHAT -> handleChat(senderPhoneNumber, incoming);
            case TYPING -> handleEphemeral(senderPhoneNumber, incoming);
            case SEEN -> handleSeen(senderPhoneNumber, incoming);
            // DELIVERED is server-generated only (it asserts the server actually routed the message live) — never accepted from a client
            case DELIVERED -> print("Rejected DELIVERED from " + senderPhoneNumber + " — server-generated only");
            case SENT -> print("Rejected SENT from " + senderPhoneNumber + " — server-generated only");
            case CALL_REQUEST -> handleCallRequest(senderPhoneNumber, incoming);
            case CALL_ACCEPT -> handleCallAccept(senderPhoneNumber, incoming);
            case CALL_REJECT -> handleCallReject(senderPhoneNumber, incoming);
            case OFFER, ANSWER, ICE_CANDIDATE -> handleSignalRelay(senderPhoneNumber, incoming);
            case CALL_END -> handleCallEnd(senderPhoneNumber, incoming);
        }
    }

    private void handleChat(String senderPhoneNumber, SocketMessage incoming) throws IOException {
        if (contactService.isBlockedBy(incoming.recipientPhoneNumber(), senderPhoneNumber)) {
            // Blocked: nothing persisted, routed or pushed. The sender still gets its SENT ack, exactly as for an
            // offline recipient (one tick that never becomes two), so blocking is not observable from their side.
            SocketMessage sentAck = new SocketMessage(
                    new ObjectId().toHexString(), MessageType.SENT, senderPhoneNumber, incoming.recipientPhoneNumber(),
                    null, null, Instant.now(), incoming.clientMessageId()
            );
            sessionRegistry.sendTo(senderPhoneNumber, new TextMessage(objectMapper.writeValueAsString(sentAck)));
            print("Dropped CHAT from " + senderPhoneNumber + " — blocked by recipient");
            return;
        }

        Message saved = messageService.saveMessage(new SocketMessage(
                null, incoming.type(), senderPhoneNumber, incoming.recipientPhoneNumber(),
                incoming.payload(), null, Instant.now()
        ));

        SocketMessage outgoing = new SocketMessage(
                saved.getId(), saved.getType(), saved.getSenderPhoneNumber(), saved.getRecipientPhoneNumber(),
                saved.getPayload(), null, saved.getSentAt()
        );

        // SENT goes back to the sender before anything is routed, so it learns the persisted id (keyed to its own
        // clientMessageId) before any DELIVERED/SEEN for that id can arrive -- whether or not the recipient is online
        SocketMessage sentAck = new SocketMessage(
                saved.getId(), MessageType.SENT, senderPhoneNumber, outgoing.recipientPhoneNumber(),
                null, null, saved.getSentAt(), incoming.clientMessageId()
        );
        sessionRegistry.sendTo(senderPhoneNumber, new TextMessage(objectMapper.writeValueAsString(sentAck)));

        boolean delivered = sessionRegistry.sendTo(
                outgoing.recipientPhoneNumber(), new TextMessage(objectMapper.writeValueAsString(outgoing))
        );

        print((delivered ? "Routed " : "Recipient offline, dropped ") + "CHAT from "
                + senderPhoneNumber + " to " + outgoing.recipientPhoneNumber());

        if (delivered) {
            messageService.markDelivered(saved.getId());
            SocketMessage deliveredAck = new SocketMessage(
                    saved.getId(), MessageType.DELIVERED, outgoing.recipientPhoneNumber(), senderPhoneNumber,
                    null, null, Instant.now()
            );
            sessionRegistry.sendTo(senderPhoneNumber, new TextMessage(objectMapper.writeValueAsString(deliveredAck)));
        } else {
            pushNotificationService.notifyIncomingMessage(outgoing.recipientPhoneNumber(), senderPhoneNumber);
        }
    }

    private void handleEphemeral(String senderPhoneNumber, SocketMessage incoming) throws IOException {
        if (contactService.isBlockedBy(incoming.recipientPhoneNumber(), senderPhoneNumber)) {
            print("Dropped " + incoming.type() + " from " + senderPhoneNumber + " — blocked by recipient");
            return;
        }

        SocketMessage outgoing = new SocketMessage(
                null, incoming.type(), senderPhoneNumber, incoming.recipientPhoneNumber(),
                incoming.payload(), null, Instant.now()
        );

        boolean delivered = sessionRegistry.sendTo(
                incoming.recipientPhoneNumber(), new TextMessage(objectMapper.writeValueAsString(outgoing))
        );

        print((delivered ? "Routed " : "Recipient offline, dropped ") + incoming.type()
                + " from " + senderPhoneNumber + " to " + incoming.recipientPhoneNumber());
    }

    private void handleSeen(String viewerPhoneNumber, SocketMessage incoming) throws IOException {
        if (incoming.id() == null) {
            print("Rejected SEEN from " + viewerPhoneNumber + " — missing message id");
            return;
        }

        Message updated;
        try {
            // markSeen verifies viewerPhoneNumber is the message's actual recipient before mutating it
            updated = messageService.markSeen(incoming.id(), viewerPhoneNumber);
        } catch (IllegalArgumentException e) {
            print("Rejected SEEN from " + viewerPhoneNumber + " for message " + incoming.id() + ": " + e.getMessage());
            return;
        }

        // routed to the message's actual original sender, not whatever recipientPhoneNumber the client supplied
        SocketMessage outgoing = new SocketMessage(
                updated.getId(), MessageType.SEEN, viewerPhoneNumber, updated.getSenderPhoneNumber(),
                null, null, Instant.now()
        );

        boolean delivered = sessionRegistry.sendTo(
                updated.getSenderPhoneNumber(), new TextMessage(objectMapper.writeValueAsString(outgoing))
        );

        print((delivered ? "Routed " : "Original sender offline, dropped ") + "SEEN ack from "
                + viewerPhoneNumber + " to " + updated.getSenderPhoneNumber());
    }

    // callId is always client-generated (a UUID minted by the caller) so both sides know it before the server does any work
    private void handleCallRequest(String callerPhoneNumber, SocketMessage incoming) throws IOException {
        if (incoming.callId() == null) {
            print("Rejected CALL_REQUEST from " + callerPhoneNumber + " — missing callId");
            return;
        }
        if (callRegistry.exists(incoming.callId())) {
            print("Rejected CALL_REQUEST from " + callerPhoneNumber + " — callId already in use: " + incoming.callId());
            return;
        }

        String calleePhoneNumber = incoming.recipientPhoneNumber();
        if (contactService.isBlockedBy(calleePhoneNumber, callerPhoneNumber)) {
            // indistinguishable from an offline callee for the caller; the callee is never rung or pushed
            print("CALL_REQUEST from " + callerPhoneNumber + " to " + calleePhoneNumber + " — blocked by callee");
            relay(MessageType.CALL_END, calleePhoneNumber, callerPhoneNumber, "callee offline", incoming.callId());
            return;
        }
        // registered before relaying, not after -- otherwise a callee fast enough to reply before this
        // method returns could have its CALL_ACCEPT rejected as "call not found" (a real race hit in testing)
        callRegistry.create(incoming.callId(), callerPhoneNumber, calleePhoneNumber);

        boolean rung = relay(MessageType.CALL_REQUEST, callerPhoneNumber, calleePhoneNumber, incoming.payload(), incoming.callId());

        if (!rung) {
            callRegistry.remove(incoming.callId());
            print("CALL_REQUEST from " + callerPhoneNumber + " to " + calleePhoneNumber + " — callee offline, call not started");
            pushNotificationService.notifyIncomingCall(calleePhoneNumber, callerPhoneNumber, incoming.callId());
            relay(MessageType.CALL_END, calleePhoneNumber, callerPhoneNumber, "callee offline", incoming.callId());
        }
    }

    private void handleCallAccept(String calleePhoneNumber, SocketMessage incoming) throws IOException {
        CallState call = requireCallParticipant(incoming.callId(), calleePhoneNumber);
        if (call == null) return;

        if (!call.getCalleePhoneNumber().equals(calleePhoneNumber) || call.getStatus() != CallStatus.RINGING) {
            print("Rejected CALL_ACCEPT from " + calleePhoneNumber + " for call " + incoming.callId()
                    + " — not the callee or call not ringing");
            return;
        }

        call.setStatus(CallStatus.ACTIVE);
        relay(MessageType.CALL_ACCEPT, calleePhoneNumber, call.getCallerPhoneNumber(), null, incoming.callId());
    }

    private void handleCallReject(String calleePhoneNumber, SocketMessage incoming) throws IOException {
        CallState call = requireCallParticipant(incoming.callId(), calleePhoneNumber);
        if (call == null) return;

        if (!call.getCalleePhoneNumber().equals(calleePhoneNumber) || call.getStatus() != CallStatus.RINGING) {
            print("Rejected CALL_REJECT from " + calleePhoneNumber + " for call " + incoming.callId()
                    + " — not the callee or call not ringing");
            return;
        }

        callRegistry.remove(incoming.callId());
        relay(MessageType.CALL_REJECT, calleePhoneNumber, call.getCallerPhoneNumber(), null, incoming.callId());
    }

    // offer/answer/ice-candidate: the server never inspects the payload, it's an opaque relay between the two participants
    private void handleSignalRelay(String senderPhoneNumber, SocketMessage incoming) throws IOException {
        CallState call = requireCallParticipant(incoming.callId(), senderPhoneNumber);
        if (call == null) return;

        relay(incoming.type(), senderPhoneNumber, call.otherParticipant(senderPhoneNumber), incoming.payload(), incoming.callId());
    }

    private void handleCallEnd(String senderPhoneNumber, SocketMessage incoming) throws IOException {
        CallState call = requireCallParticipant(incoming.callId(), senderPhoneNumber);
        if (call == null) return;

        callRegistry.remove(incoming.callId());
        relay(MessageType.CALL_END, senderPhoneNumber, call.otherParticipant(senderPhoneNumber), incoming.payload(), incoming.callId());
    }

    private CallState requireCallParticipant(String callId, String phoneNumber) {
        if (callId == null) {
            print("Rejected call signaling from " + phoneNumber + " — missing callId");
            return null;
        }
        Optional<CallState> call = callRegistry.get(callId);
        if (call.isEmpty() || !call.get().hasParticipant(phoneNumber)) {
            print("Rejected call signaling from " + phoneNumber + " for call " + callId + " — call not found or not a participant");
            return null;
        }
        return call.get();
    }

    private boolean relay(MessageType type, String senderPhoneNumber, String recipientPhoneNumber, String payload, String callId) throws IOException {
        SocketMessage outgoing = new SocketMessage(null, type, senderPhoneNumber, recipientPhoneNumber, payload, callId, Instant.now());
        boolean delivered = sessionRegistry.sendTo(recipientPhoneNumber, new TextMessage(objectMapper.writeValueAsString(outgoing)));
        print((delivered ? "Routed " : "Recipient offline, dropped ") + type + " from " + senderPhoneNumber
                + " to " + recipientPhoneNumber + (callId != null ? " (call " + callId + ")" : ""));
        return delivered;
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String phoneNumber = (String) session.getAttributes().get("phoneNumber");
        // false when this user already reconnected on a newer socket: that socket owns presence and calls now,
        // so closing this stale one must not mark them offline or end their calls
        if (!sessionRegistry.remove(phoneNumber, session)) {
            print("Stale connection closed for: " + phoneNumber + " (a newer session is registered)");
            return;
        }
        presenceService.markOffline(phoneNumber);

        callRegistry.findActiveCallInvolving(phoneNumber).ifPresent(call -> {
            callRegistry.remove(call.getCallId());
            String otherParty = call.otherParticipant(phoneNumber);
            try {
                relay(MessageType.CALL_END, phoneNumber, otherParty, "peer disconnected", call.getCallId());
            } catch (IOException e) {
                print("Failed to notify " + otherParty + " of disconnect during call " + call.getCallId() + ": " + e.getMessage());
            }
        });

        print("Connection closed for: " + phoneNumber);
    }

    private void print(String message) {
        System.out.println(message);
    }
}
