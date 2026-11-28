package org.uj777.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.uj777.dto.conversation.ConversationResponse;
import org.uj777.dto.message.MessageType;
import org.uj777.entity.DeliveryStatus;
import org.uj777.entity.Message;
import org.uj777.entity.User;
import org.uj777.repository.MessageRepository;
import org.uj777.repository.UserRepository;
import org.uj777.repository.projection.ConversationSummary;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationServiceImplTest {

    private static final String ME = "+910000000001";
    private static final String BOB = "+910000000002";
    private static final String GHOST = "+910000000009";

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private UserRepository userRepository;
    @InjectMocks
    private ConversationServiceImpl conversationService;

    @Test
    void mapsSummariesToResponsesWithPeerProfile() {
        when(userRepository.existsByPhoneNumber(ME)).thenReturn(true);
        when(messageRepository.findConversationSummaries(ME)).thenReturn(List.of(
                new ConversationSummary(BOB, message("m1", BOB, ME, "hey"), 3),
                new ConversationSummary(GHOST, message("m2", ME, GHOST, "anyone?"), 0)
        ));
        when(userRepository.findByPhoneNumberIn(List.of(BOB, GHOST))).thenReturn(List.of(
                User.builder().phoneNumber(BOB).username("bob").displayName("Bob B").build()
        ));

        List<ConversationResponse> result = conversationService.getConversations(ME);

        assertThat(result).hasSize(2);
        ConversationResponse bob = result.get(0);
        assertThat(bob.peerPhoneNumber()).isEqualTo(BOB);
        assertThat(bob.peerUsername()).isEqualTo("bob");
        assertThat(bob.peerDisplayName()).isEqualTo("Bob B");
        assertThat(bob.unreadCount()).isEqualTo(3);
        assertThat(bob.lastMessage().id()).isEqualTo("m1");
        assertThat(bob.lastMessage().senderPhoneNumber()).isEqualTo(BOB);
        assertThat(bob.lastMessage().payload()).isEqualTo("hey");

        // a CHAT to an unregistered number is persisted, so the peer can legitimately have no user row
        ConversationResponse ghost = result.get(1);
        assertThat(ghost.peerPhoneNumber()).isEqualTo(GHOST);
        assertThat(ghost.peerUsername()).isNull();
        assertThat(ghost.peerDisplayName()).isNull();
    }

    @Test
    void returnsEmptyListWhenCallerHasNoMessages() {
        when(userRepository.existsByPhoneNumber(ME)).thenReturn(true);
        when(messageRepository.findConversationSummaries(ME)).thenReturn(List.of());

        assertThat(conversationService.getConversations(ME)).isEmpty();
    }

    @Test
    void rejectsUnknownCaller() {
        when(userRepository.existsByPhoneNumber(ME)).thenReturn(false);

        assertThatThrownBy(() -> conversationService.getConversations(ME))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("User not found");
        verify(messageRepository, never()).findConversationSummaries(any());
    }

    @Test
    void refusesToReturnAConversationTheCallerIsNotPartOf() {
        when(userRepository.existsByPhoneNumber(ME)).thenReturn(true);
        when(messageRepository.findConversationSummaries(ME)).thenReturn(List.of(
                new ConversationSummary(BOB, message("m1", BOB, GHOST, "not for you"), 1)
        ));

        assertThatThrownBy(() -> conversationService.getConversations(ME))
                .isInstanceOf(IllegalStateException.class);
    }

    private Message message(String id, String from, String to, String payload) {
        return Message.builder().id(id).senderPhoneNumber(from).recipientPhoneNumber(to)
                .type(MessageType.CHAT).payload(payload).sentAt(Instant.now()).status(DeliveryStatus.SENT).build();
    }
}
