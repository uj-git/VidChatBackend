package org.uj777.dto.conversation;

public record ConversationResponse(
        String peerPhoneNumber,
        String peerDisplayName,
        String peerUsername,
        LastMessageResponse lastMessage,
        long unreadCount
) {}
