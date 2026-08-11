package org.uj777.service;

import org.uj777.dto.message.MessageResponse;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.Message;

import java.util.List;

public interface MessageService {
    Message saveMessage(SocketMessage message);
    List<MessageResponse> getConversation(String selfPhoneNumber, String peerPhoneNumber);
    void markDelivered(String messageId);
    Message markSeen(String messageId, String viewerPhoneNumber);
}
