package org.uj777.service;

import org.uj777.dto.message.ChatSaveResult;
import org.uj777.dto.message.MessageResponse;
import org.uj777.entity.Message;

import java.time.Instant;
import java.util.List;

public interface MessageService {
    ChatSaveResult saveChat(String id, String senderPhoneNumber, String recipientPhoneNumber, String payload);
    List<MessageResponse> getConversation(String selfPhoneNumber, String peerPhoneNumber, int page, int size, Instant since);
    List<Message> findUndelivered(String recipientPhoneNumber);
    void markDelivered(String messageId);
    Message markSeen(String messageId, String viewerPhoneNumber);
}
