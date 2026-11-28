package org.uj777.repository.projection;

import org.springframework.data.annotation.Id;
import org.uj777.entity.Message;

// Read-only shape of one $group bucket from MessageRepository.findConversationSummaries -- not a stored document
public record ConversationSummary(
        @Id String peerPhoneNumber,
        Message lastMessage,
        long unreadCount
) {}
