package org.uj777.websocket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.uj777.dto.message.ChatSaveResult;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketErrorCode;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.Message;
import org.uj777.service.ContactService;
import org.uj777.service.MessageService;
import org.uj777.service.PushNotificationService;
import org.uj777.service.UserService;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

// CHAT, TYPING, SEEN and catch-up delivery of messages that arrived while the recipient was offline.
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatMessageRouter {

    private static final Pattern UUID_FORMAT =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE);

    private final SocketMessenger messenger;
    private final MessageService messageService;
    private final ContactService contactService;
    private final PushNotificationService pushNotificationService;
    private final UserService userService;

    // The client mints the message id (a UUID) so it knows it before the server answers: the optimistic bubble,
    // the SENT/DELIVERED/SEEN acks and any retry after a dropped connection all refer to the same id.
    public void handleChat(String senderPhoneNumber, SocketMessage incoming) {
        String recipientPhoneNumber = incoming.recipientPhoneNumber();
        if (incoming.id() == null || !UUID_FORMAT.matcher(incoming.id()).matches()) {
            reject(senderPhoneNumber, SocketErrorCode.INVALID_ID, incoming.id(), "CHAT id must be a client-generated UUID");
            return;
        }
        // canonical lowercase so a retry differing only in case is still recognised as the same message
        String id = incoming.id().toLowerCase(Locale.ROOT);
        if (!validRecipient(senderPhoneNumber, recipientPhoneNumber, id)) {
            return;
        }
        if (incoming.payload() == null || incoming.payload().isBlank()) {
            reject(senderPhoneNumber, SocketErrorCode.MISSING_PAYLOAD, id, "empty CHAT");
            return;
        }

        if (contactService.isBlockedBy(recipientPhoneNumber, senderPhoneNumber)) {
            // Blocked: nothing persisted, routed or pushed. The sender still gets its SENT ack, exactly as for an
            // offline recipient (one tick that never becomes two), so blocking is not observable from their side.
            sendSentAck(senderPhoneNumber, recipientPhoneNumber, id, Instant.now());
            log.info("Dropped CHAT {} from {}: blocked by recipient", id, senderPhoneNumber);
            return;
        }

        ChatSaveResult result = messageService.saveChat(id, senderPhoneNumber, recipientPhoneNumber, incoming.payload());
        Message saved = result.message();
        switch (result.outcome()) {
            case CONFLICT -> {
                reject(senderPhoneNumber, SocketErrorCode.ID_CONFLICT, id, "id belongs to another sender's message");
                return;
            }
            case DUPLICATE -> {
                // a retry of something already stored: re-ack so the client can stop retrying, but routing or
                // pushing again would show the recipient the same message twice
                sendSentAck(senderPhoneNumber, saved.getRecipientPhoneNumber(), saved.getId(), saved.getSentAt());
                log.info("Duplicate CHAT {} from {}: re-acked", id, senderPhoneNumber);
                return;
            }
            case CREATED -> {
                // fall through to delivery
            }
        }

        // SENT goes out once persisted and before routing, so it always precedes any DELIVERED/SEEN for this id
        sendSentAck(senderPhoneNumber, recipientPhoneNumber, saved.getId(), saved.getSentAt());

        if (deliver(saved)) {
            log.debug("Routed CHAT {} from {} to {}", id, senderPhoneNumber, recipientPhoneNumber);
        } else {
            log.debug("Recipient {} offline, CHAT {} stored for catch-up", recipientPhoneNumber, id);
            pushNotificationService.notifyIncomingMessage(recipientPhoneNumber, senderPhoneNumber);
        }
    }

    public void handleTyping(String senderPhoneNumber, SocketMessage incoming) {
        String recipientPhoneNumber = incoming.recipientPhoneNumber();
        if (!validRecipient(senderPhoneNumber, recipientPhoneNumber, null)) {
            return;
        }
        if (contactService.isBlockedBy(recipientPhoneNumber, senderPhoneNumber)) {
            log.debug("Dropped TYPING from {}: blocked by recipient", senderPhoneNumber);
            return;
        }
        messenger.relay(MessageType.TYPING, senderPhoneNumber, recipientPhoneNumber, incoming.payload(), null);
    }

    public void handleSeen(String viewerPhoneNumber, SocketMessage incoming) {
        if (incoming.id() == null) {
            reject(viewerPhoneNumber, SocketErrorCode.INVALID_ID, null, "SEEN without a message id");
            return;
        }

        Message updated;
        try {
            // markSeen verifies viewerPhoneNumber is the message's actual recipient before mutating it
            updated = messageService.markSeen(incoming.id().toLowerCase(Locale.ROOT), viewerPhoneNumber);
        } catch (IllegalArgumentException e) {
            // "not found" and "not yours" share one code so the error can't be used to probe other users' ids
            reject(viewerPhoneNumber, SocketErrorCode.SEEN_REJECTED, incoming.id(), e.getMessage());
            return;
        }

        // routed to the message's actual original sender, not whatever recipientPhoneNumber the client supplied
        messenger.send(updated.getSenderPhoneNumber(), new SocketMessage(
                updated.getId(), MessageType.SEEN, viewerPhoneNumber, updated.getSenderPhoneNumber(), null, null, Instant.now()));
    }

    // Called once a user's socket is registered: everything that reached the server while they were offline is
    // pushed in send order, marked DELIVERED, and each original sender that is online gets its DELIVERED ack.
    // Stops at the first failed write; whatever is left stays SENT and is retried on the next connect.
    public void deliverPending(String recipientPhoneNumber) {
        List<Message> pending = messageService.findUndelivered(recipientPhoneNumber);
        for (Message message : pending) {
            if (!deliver(message)) {
                log.info("Catch-up for {} interrupted after a failed write; the rest stays pending", recipientPhoneNumber);
                return;
            }
        }
        if (!pending.isEmpty()) {
            log.info("Delivered {} pending message(s) to {}", pending.size(), recipientPhoneNumber);
        }
    }

    private boolean deliver(Message message) {
        boolean delivered = messenger.send(message.getRecipientPhoneNumber(), new SocketMessage(
                message.getId(), MessageType.CHAT, message.getSenderPhoneNumber(), message.getRecipientPhoneNumber(),
                message.getPayload(), null, message.getSentAt()));
        if (delivered) {
            messageService.markDelivered(message.getId());
            messenger.send(message.getSenderPhoneNumber(), new SocketMessage(
                    message.getId(), MessageType.DELIVERED, message.getRecipientPhoneNumber(), message.getSenderPhoneNumber(),
                    null, null, Instant.now()));
        }
        return delivered;
    }

    private boolean validRecipient(String senderPhoneNumber, String recipientPhoneNumber, String id) {
        if (recipientPhoneNumber == null) {
            reject(senderPhoneNumber, SocketErrorCode.MISSING_RECIPIENT, id, "missing recipientPhoneNumber");
            return false;
        }
        if (recipientPhoneNumber.equals(senderPhoneNumber)) {
            reject(senderPhoneNumber, SocketErrorCode.SELF_RECIPIENT, id, "recipient is the sender");
            return false;
        }
        if (!userService.isRegistered(recipientPhoneNumber)) {
            reject(senderPhoneNumber, SocketErrorCode.UNKNOWN_RECIPIENT, id, recipientPhoneNumber + " is not registered");
            return false;
        }
        return true;
    }

    private void reject(String phoneNumber, SocketErrorCode code, String id, String detail) {
        log.info("Rejected frame from {}: {} ({})", phoneNumber, code, detail);
        messenger.sendError(phoneNumber, code, id, null);
    }

    private void sendSentAck(String senderPhoneNumber, String recipientPhoneNumber, String id, Instant sentAt) {
        messenger.send(senderPhoneNumber, new SocketMessage(
                id, MessageType.SENT, senderPhoneNumber, recipientPhoneNumber, null, null, sentAt));
    }
}
