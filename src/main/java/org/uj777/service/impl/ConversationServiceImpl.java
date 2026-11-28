package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.uj777.dto.conversation.ConversationResponse;
import org.uj777.dto.conversation.LastMessageResponse;
import org.uj777.entity.Message;
import org.uj777.entity.User;
import org.uj777.repository.MessageRepository;
import org.uj777.repository.UserRepository;
import org.uj777.repository.projection.ConversationSummary;
import org.uj777.service.ConversationService;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ConversationServiceImpl implements ConversationService {

    private final MessageRepository messageRepository;
    private final UserRepository userRepository;

    @Override
    public List<ConversationResponse> getConversations(String selfPhoneNumber) {
        if (!userRepository.existsByPhoneNumber(selfPhoneNumber)) {
            throw new IllegalArgumentException("User not found");
        }

        List<ConversationSummary> summaries = messageRepository.findConversationSummaries(selfPhoneNumber);
        summaries.forEach(summary -> verifyParticipant(summary, selfPhoneNumber));

        // one batched Postgres lookup for every peer, not one query per conversation
        Map<String, User> peers = userRepository.findByPhoneNumberIn(
                        summaries.stream().map(ConversationSummary::peerPhoneNumber).toList())
                .stream()
                .collect(Collectors.toMap(User::getPhoneNumber, Function.identity()));

        return summaries.stream()
                .map(summary -> toResponse(summary, peers.get(summary.peerPhoneNumber())))
                .toList();
    }

    // Defence in depth: the aggregation's $match already scopes to the caller, but never return a
    // conversation the caller isn't actually part of, even if that query is later changed incorrectly
    private void verifyParticipant(ConversationSummary summary, String selfPhoneNumber) {
        Message last = summary.lastMessage();
        boolean isParticipant = selfPhoneNumber.equals(last.getSenderPhoneNumber())
                || selfPhoneNumber.equals(last.getRecipientPhoneNumber());
        if (!isParticipant) {
            throw new IllegalStateException("Conversation query returned a message the caller is not part of");
        }
    }

    // peer may be null: CHAT to an unregistered number is still persisted, so the conversation exists without a user row
    private ConversationResponse toResponse(ConversationSummary summary, User peer) {
        Message last = summary.lastMessage();
        return new ConversationResponse(
                summary.peerPhoneNumber(),
                peer != null ? peer.getDisplayName() : null,
                peer != null ? peer.getUsername() : null,
                new LastMessageResponse(last.getId(), last.getSenderPhoneNumber(), last.getPayload(),
                        last.getSentAt(), last.getStatus()),
                summary.unreadCount()
        );
    }
}
