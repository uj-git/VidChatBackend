package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.uj777.dto.message.MessageResponse;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.DeliveryStatus;
import org.uj777.entity.Message;
import org.uj777.repository.MessageRepository;
import org.uj777.service.MessageService;

import java.util.List;

@Service
@RequiredArgsConstructor
public class MessageServiceImpl implements MessageService {

    private final MessageRepository messageRepository;

    @Override
    public Message saveMessage(SocketMessage message) {
        Message entity = Message.builder()
                .senderPhoneNumber(message.senderPhoneNumber())
                .recipientPhoneNumber(message.recipientPhoneNumber())
                .type(message.type())
                .payload(message.payload())
                .sentAt(message.timestamp())
                .build();
        return messageRepository.save(entity);
    }

    @Override
    public List<MessageResponse> getConversation(String selfPhoneNumber, String peerPhoneNumber) {
        return messageRepository
                .findBySenderPhoneNumberAndRecipientPhoneNumberOrSenderPhoneNumberAndRecipientPhoneNumberOrderBySentAtAsc(
                        selfPhoneNumber, peerPhoneNumber, peerPhoneNumber, selfPhoneNumber
                )
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    public void markDelivered(String messageId) {
        messageRepository.findById(messageId).ifPresent(message -> {
            message.setStatus(DeliveryStatus.DELIVERED);
            messageRepository.save(message);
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
