package org.uj777.service;

import org.uj777.dto.conversation.ConversationResponse;

import java.util.List;

public interface ConversationService {
    List<ConversationResponse> getConversations(String selfPhoneNumber);
}
