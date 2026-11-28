package org.uj777.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.uj777.dto.message.ChatSaveResult;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.Message;
import org.uj777.service.ContactService;
import org.uj777.service.MessageService;
import org.uj777.service.PushNotificationService;
import org.uj777.service.UserService;
import org.uj777.dto.message.SocketErrorCode;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatMessageRouterTest {

    private static final String ALICE = "+910000000001";
    private static final String BOB = "+910000000002";
    private static final String MALLORY = "+910000000003";
    private static final String ID = "2f1c7a5e-9b1d-4c3e-8f00-1234567890ab";

    private SocketMessenger messenger;
    private MessageService messageService;
    private ContactService contactService;
    private PushNotificationService pushNotificationService;
    private ChatMessageRouter router;
    private UserService userService;

    @BeforeEach
    void setUp() {
        messenger = mock(SocketMessenger.class);
        messageService = mock(MessageService.class);
        contactService = mock(ContactService.class);
        pushNotificationService = mock(PushNotificationService.class);
        userService = mock(UserService.class);
        when(userService.isRegistered(anyString())).thenReturn(true);
        router = new ChatMessageRouter(messenger, messageService, contactService, pushNotificationService, userService);
    }

    @Test
    void newChatIsAckedWithTheClientIdThenRoutedThenMarkedDelivered() {
        when(messageService.saveChat(ID, ALICE, BOB, "hi")).thenReturn(result(ChatSaveResult.Outcome.CREATED, ALICE));
        when(messenger.send(any(), any())).thenReturn(true);

        router.handleChat(ALICE, chat(ID));

        ArgumentCaptor<SocketMessage> frames = ArgumentCaptor.forClass(SocketMessage.class);
        InOrder order = inOrder(messenger, messageService);
        order.verify(messenger).send(eq(ALICE), frames.capture());
        order.verify(messenger).send(eq(BOB), frames.capture());
        order.verify(messageService).markDelivered(ID);
        order.verify(messenger).send(eq(ALICE), frames.capture());
        assertThat(frames.getAllValues()).extracting(SocketMessage::type)
                .containsExactly(MessageType.SENT, MessageType.CHAT, MessageType.DELIVERED);
        assertThat(frames.getAllValues()).extracting(SocketMessage::id).containsOnly(ID);
    }

    @Test
    void offlineRecipientGetsAPushAndTheSenderOnlyGetsSent() {
        when(messageService.saveChat(ID, ALICE, BOB, "hi")).thenReturn(result(ChatSaveResult.Outcome.CREATED, ALICE));
        when(messenger.send(eq(ALICE), any())).thenReturn(true);
        when(messenger.send(eq(BOB), any())).thenReturn(false);

        router.handleChat(ALICE, chat(ID));

        verify(messenger, times(1)).send(eq(ALICE), any());
        verify(messageService, never()).markDelivered(any());
        verify(pushNotificationService).notifyIncomingMessage(BOB, ALICE);
    }

    @Test
    void retryOfAStoredIdIsReAckedButNotRoutedOrPushedAgain() {
        when(messageService.saveChat(ID, ALICE, BOB, "hi")).thenReturn(result(ChatSaveResult.Outcome.DUPLICATE, ALICE));

        router.handleChat(ALICE, chat(ID));

        ArgumentCaptor<SocketMessage> toAlice = ArgumentCaptor.forClass(SocketMessage.class);
        verify(messenger).send(eq(ALICE), toAlice.capture());
        assertThat(toAlice.getValue().type()).isEqualTo(MessageType.SENT);
        assertThat(toAlice.getValue().id()).isEqualTo(ID);
        verify(messenger, never()).send(eq(BOB), any());
        verify(pushNotificationService, never()).notifyIncomingMessage(any(), any());
    }

    @Test
    void reusingSomeoneElsesIdIsRejected() {
        when(messageService.saveChat(ID, MALLORY, BOB, "hi")).thenReturn(result(ChatSaveResult.Outcome.CONFLICT, ALICE));

        router.handleChat(MALLORY, chat(ID));

        verify(messenger, never()).send(eq(BOB), any());
        verify(messenger, never()).send(eq(MALLORY), any());
        verify(messenger).sendError(MALLORY, SocketErrorCode.ID_CONFLICT, ID, null);
    }

    @Test
    void chatToAnUnregisteredNumberIsAnErrorAndNotStored() {
        when(userService.isRegistered(BOB)).thenReturn(false);

        router.handleChat(ALICE, chat(ID));

        verify(messenger).sendError(ALICE, SocketErrorCode.UNKNOWN_RECIPIENT, ID, null);
        verify(messageService, never()).saveChat(any(), any(), any(), any());
    }

    @Test
    void chatToYourselfOrWithoutTextOrRecipientIsAnError() {
        router.handleChat(BOB, chat(ID));
        router.handleChat(ALICE, new SocketMessage(ID, MessageType.CHAT, null, BOB, "  ", null, null));
        router.handleChat(ALICE, new SocketMessage(ID, MessageType.CHAT, null, null, "hi", null, null));

        verify(messenger).sendError(BOB, SocketErrorCode.SELF_RECIPIENT, ID, null);
        verify(messenger).sendError(ALICE, SocketErrorCode.MISSING_PAYLOAD, ID, null);
        verify(messenger).sendError(ALICE, SocketErrorCode.MISSING_RECIPIENT, ID, null);
        verify(messageService, never()).saveChat(any(), any(), any(), any());
    }

    @Test
    void rejectedSeenIsAnError() {
        when(messageService.markSeen(ID, ALICE)).thenThrow(new IllegalArgumentException("This message was not sent to you"));

        router.handleSeen(ALICE, new SocketMessage(ID, MessageType.SEEN, null, null, null, null, null));

        verify(messenger).sendError(ALICE, SocketErrorCode.SEEN_REJECTED, ID, null);
        verify(messenger, never()).send(any(), any());
    }

    @Test
    void chatWithoutAUuidIdIsRejectedBeforeAnythingIsStored() {
        router.handleChat(ALICE, chat(null));
        router.handleChat(ALICE, chat("not-a-uuid"));

        verify(messageService, never()).saveChat(any(), any(), any(), any());
        verify(messenger, never()).send(any(), any());
        verify(messenger).sendError(ALICE, SocketErrorCode.INVALID_ID, null, null);
        verify(messenger).sendError(ALICE, SocketErrorCode.INVALID_ID, "not-a-uuid", null);
    }

    @Test
    void idIsNormalisedToLowercase() {
        when(messageService.saveChat(ID, ALICE, BOB, "hi")).thenReturn(result(ChatSaveResult.Outcome.CREATED, ALICE));

        router.handleChat(ALICE, chat(ID.toUpperCase()));

        verify(messageService).saveChat(ID, ALICE, BOB, "hi");
    }

    @Test
    void chatToABlockerIsNotPersistedRoutedOrPushedButStillLooksSent() {
        when(contactService.isBlockedBy(BOB, ALICE)).thenReturn(true);

        router.handleChat(ALICE, chat(ID));

        ArgumentCaptor<SocketMessage> toAlice = ArgumentCaptor.forClass(SocketMessage.class);
        verify(messenger).send(eq(ALICE), toAlice.capture());
        assertThat(toAlice.getValue().type()).isEqualTo(MessageType.SENT);
        assertThat(toAlice.getValue().id()).isEqualTo(ID);
        verify(messenger, never()).send(eq(BOB), any());
        verify(messageService, never()).saveChat(any(), any(), any(), any());
        verify(pushNotificationService, never()).notifyIncomingMessage(any(), any());
    }

    @Test
    void typingToABlockerIsDropped() {
        when(contactService.isBlockedBy(BOB, ALICE)).thenReturn(true);

        router.handleTyping(ALICE, new SocketMessage(null, MessageType.TYPING, null, BOB, null, null, null));

        verify(messenger, never()).relay(any(), any(), any(), any(), any());
    }

    @Test
    void pendingMessagesAreDeliveredInOrderAndEachSenderIsAcked() {
        Message first = message("11111111-1111-1111-1111-111111111111", ALICE);
        Message second = message("22222222-2222-2222-2222-222222222222", MALLORY);
        when(messageService.findUndelivered(BOB)).thenReturn(List.of(first, second));
        when(messenger.send(any(), any())).thenReturn(true);

        router.deliverPending(BOB);

        ArgumentCaptor<SocketMessage> toBob = ArgumentCaptor.forClass(SocketMessage.class);
        verify(messenger, times(2)).send(eq(BOB), toBob.capture());
        assertThat(toBob.getAllValues()).extracting(SocketMessage::id).containsExactly(first.getId(), second.getId());
        verify(messageService).markDelivered(first.getId());
        verify(messageService).markDelivered(second.getId());
        verify(messenger).send(eq(ALICE), any());
        verify(messenger).send(eq(MALLORY), any());
    }

    @Test
    void pendingDeliveryStopsAtTheFirstFailedWrite() {
        Message first = message("11111111-1111-1111-1111-111111111111", ALICE);
        Message second = message("22222222-2222-2222-2222-222222222222", ALICE);
        when(messageService.findUndelivered(BOB)).thenReturn(List.of(first, second));
        when(messenger.send(eq(BOB), any())).thenReturn(false);

        router.deliverPending(BOB);

        verify(messenger, times(1)).send(eq(BOB), any());
        verify(messageService, never()).markDelivered(anyString());
    }

    private SocketMessage chat(String id) {
        return new SocketMessage(id, MessageType.CHAT, null, BOB, "hi", null, null);
    }

    private ChatSaveResult result(ChatSaveResult.Outcome outcome, String storedSender) {
        return new ChatSaveResult(outcome, message(ID, storedSender));
    }

    private Message message(String id, String sender) {
        return Message.builder().id(id).type(MessageType.CHAT).senderPhoneNumber(sender).recipientPhoneNumber(BOB)
                .payload("hi").sentAt(Instant.now()).build();
    }
}
