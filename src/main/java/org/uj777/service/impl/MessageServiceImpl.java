package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.uj777.dto.message.ChatSaveResult;
import org.uj777.dto.message.MessageResponse;
import org.uj777.dto.message.MessageType;
import org.uj777.entity.DeliveryStatus;
import org.uj777.entity.Message;
import org.uj777.repository.MessageRepository;
import org.uj777.service.MessageService;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MessageServiceImpl implements MessageService {

    static final int MAX_PAGE_SIZE = 200;

    private final MessageRepository messageRepository;

    @Override
    public ChatSaveResult saveChat(String id, String senderPhoneNumber, String recipientPhoneNumber, String payload) {
        Message entity = Message.builder()
                .id(id)
                .senderPhoneNumber(senderPhoneNumber)
                .recipientPhoneNumber(recipientPhoneNumber)
                .type(MessageType.CHAT)
                .payload(payload)
                .sentAt(Instant.now())
                .build();
        try {
            // insert, never save: save() is an upsert and would let any client overwrite a message by reusing its id
            return new ChatSaveResult(ChatSaveResult.Outcome.CREATED, messageRepository.insert(entity));
        } catch (DuplicateKeyException e) {
            // the _id unique index is the arbiter, so two concurrent retries of one id can't both be CREATED
            Message existing = messageRepository.findById(id).orElseThrow(() -> e);
            ChatSaveResult.Outcome outcome = existing.getSenderPhoneNumber().equals(senderPhoneNumber)
                    ? ChatSaveResult.Outcome.DUPLICATE
                    : ChatSaveResult.Outcome.CONFLICT;
            return new ChatSaveResult(outcome, existing);
        }
    }

    @Override
    public List<MessageResponse> getConversation(String selfPhoneNumber, String peerPhoneNumber, int page, int size, Instant since) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        // newest first, so page 0 is what a chat screen shows on open and later pages scroll back in time
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "sentAt"));
        List<Message> messages = since == null
                ? messageRepository.findConversation(selfPhoneNumber, peerPhoneNumber, pageable)
                : messageRepository.findConversationSince(selfPhoneNumber, peerPhoneNumber, since, pageable);
        return messages.stream().map(this::toResponse).toList();
    }

    @Override
    public List<Message> findUndelivered(String recipientPhoneNumber) {
        return messageRepository.findByRecipientPhoneNumberAndStatusOrderBySentAtAsc(recipientPhoneNumber, DeliveryStatus.SENT);
    }

    @Override
    public void markDelivered(String messageId) {
        messageRepository.findById(messageId).ifPresent(message -> {
            // never downgrade: a SEEN can be processed before the DELIVERED bookkeeping for the same message
            if (message.getStatus() == DeliveryStatus.SENT) {
                message.setStatus(DeliveryStatus.DELIVERED);
                messageRepository.save(message);
            }
        });
    }

    @Override
    public Message markSeen(String messageId, String viewerPhoneNumber) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new IllegalArgumentException("Message not found"));

        if (!message.getRecipientPhoneNumber().equals(viewerPhoneNumber)) {
            throw new IllegalArgumentException("This message was not sent to you");
        }

        message.setStatus(DeliveryStatus.SEEN);
        return messageRepository.save(message);
    }

    private MessageResponse toResponse(Message message) {
        return new MessageResponse(
                message.getId(), message.getSenderPhoneNumber(), message.getRecipientPhoneNumber(),
                message.getType(), message.getPayload(), message.getSentAt(), message.getStatus()
        );
    }
}
