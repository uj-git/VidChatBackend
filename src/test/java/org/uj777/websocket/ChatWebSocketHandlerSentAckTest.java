package org.uj777.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.uj777.entity.Message;
import org.uj777.service.ContactService;
import org.uj777.service.MessageService;
import org.uj777.service.PresenceService;
import org.uj777.service.PushNotificationService;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatWebSocketHandlerSentAckTest {

    private static final String ALICE = "+910000000001";
    private static final String BOB = "+910000000002";

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private WebSocketSessionRegistry sessionRegistry;
    private MessageService messageService;
    private PushNotificationService pushNotificationService;
    private ContactService contactService;
    private ChatWebSocketHandler handler;
    private WebSocketSession aliceSession;

    @BeforeEach
    void setUp() {
        sessionRegistry = mock(WebSocketSessionRegistry.class);
        messageService = mock(MessageService.class);
        pushNotificationService = mock(PushNotificationService.class);
        contactService = mock(ContactService.class);
        handler = new ChatWebSocketHandler(sessionRegistry, new SocketMessenger(sessionRegistry, objectMapper),
                mock(CallSignalingRouter.class), messageService, mock(PresenceService.class),
                pushNotificationService, contactService, objectMapper);

        aliceSession = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("phoneNumber", ALICE);
        when(aliceSession.getAttributes()).thenReturn(attributes);

        when(messageService.saveMessage(any())).thenAnswer(inv -> {
            SocketMessage m = inv.getArgument(0);
            return Message.builder().id("server-id-1").type(m.type()).senderPhoneNumber(m.senderPhoneNumber())
                    .recipientPhoneNumber(m.recipientPhoneNumber()).payload(m.payload()).sentAt(m.timestamp()).build();
        });
    }

    @Test
    void senderGetsSentAckWithServerIdAndClientIdBeforeRecipientIsRouted() throws Exception {
        when(sessionRegistry.sendTo(any(), any())).thenReturn(true);

        chat("{\"type\":\"CHAT\",\"recipientPhoneNumber\":\"" + BOB + "\",\"payload\":\"hi\",\"clientMessageId\":\"local-42\"}");

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<TextMessage> frames = ArgumentCaptor.forClass(TextMessage.class);
        verify(sessionRegistry, times(3)).sendTo(to.capture(), frames.capture());

        assertThat(to.getAllValues()).containsExactly(ALICE, BOB, ALICE);
        List<JsonNode> sent = frames.getAllValues().stream().map(this::parse).toList();

        JsonNode sentAck = sent.get(0);
        assertThat(sentAck.get("type").asText()).isEqualTo("SENT");
        assertThat(sentAck.get("id").asText()).isEqualTo("server-id-1");
        assertThat(sentAck.get("clientMessageId").asText()).isEqualTo("local-42");
        assertThat(sentAck.get("recipientPhoneNumber").asText()).isEqualTo(BOB);

        // the frame the recipient sees keeps the original shape: no clientMessageId key at all
        JsonNode toBob = sent.get(1);
        assertThat(toBob.get("type").asText()).isEqualTo("CHAT");
        assertThat(toBob.get("id").asText()).isEqualTo("server-id-1");
        assertThat(toBob.has("clientMessageId")).isFalse();

        JsonNode delivered = sent.get(2);
        assertThat(delivered.get("type").asText()).isEqualTo("DELIVERED");
        assertThat(delivered.get("id").asText()).isEqualTo("server-id-1");
        assertThat(delivered.has("clientMessageId")).isFalse();
    }

    @Test
    void senderStillGetsSentAckWhenRecipientIsOffline() throws Exception {
        when(sessionRegistry.sendTo(eq(ALICE), any())).thenReturn(true);
        when(sessionRegistry.sendTo(eq(BOB), any())).thenReturn(false);

        chat("{\"type\":\"CHAT\",\"recipientPhoneNumber\":\"" + BOB + "\",\"payload\":\"hi\",\"clientMessageId\":\"local-7\"}");

        ArgumentCaptor<TextMessage> toAlice = ArgumentCaptor.forClass(TextMessage.class);
        verify(sessionRegistry).sendTo(eq(ALICE), toAlice.capture());
        JsonNode sentAck = parse(toAlice.getValue());
        assertThat(sentAck.get("type").asText()).isEqualTo("SENT");
        assertThat(sentAck.get("id").asText()).isEqualTo("server-id-1");
        assertThat(sentAck.get("clientMessageId").asText()).isEqualTo("local-7");

        InOrder order = inOrder(messageService, pushNotificationService);
        order.verify(messageService).saveMessage(any());
        order.verify(pushNotificationService).notifyIncomingMessage(BOB, ALICE);
        verify(messageService, never()).markDelivered(any());
    }

    @Test
    void sentAckOmitsClientMessageIdWhenClientDidNotSendOne() throws Exception {
        when(sessionRegistry.sendTo(any(), any())).thenReturn(true);

        chat("{\"type\":\"CHAT\",\"recipientPhoneNumber\":\"" + BOB + "\",\"payload\":\"hi\"}");

        ArgumentCaptor<TextMessage> toAlice = ArgumentCaptor.forClass(TextMessage.class);
        verify(sessionRegistry, times(2)).sendTo(eq(ALICE), toAlice.capture());
        JsonNode sentAck = parse(toAlice.getAllValues().get(0));
        assertThat(sentAck.get("type").asText()).isEqualTo("SENT");
        assertThat(sentAck.get("id").asText()).isEqualTo("server-id-1");
        assertThat(sentAck.has("clientMessageId")).isFalse();
    }

    @Test
    void chatToABlockerIsNotPersistedRoutedOrPushedButStillLooksSent() throws Exception {
        when(contactService.isBlockedBy(BOB, ALICE)).thenReturn(true);
        when(sessionRegistry.sendTo(any(), any())).thenReturn(true);

        chat("{\"type\":\"CHAT\",\"recipientPhoneNumber\":\"" + BOB + "\",\"payload\":\"hi\",\"clientMessageId\":\"local-9\"}");

        ArgumentCaptor<TextMessage> toAlice = ArgumentCaptor.forClass(TextMessage.class);
        verify(sessionRegistry).sendTo(eq(ALICE), toAlice.capture());
        JsonNode ack = parse(toAlice.getValue());
        assertThat(ack.get("type").asText()).isEqualTo("SENT");
        assertThat(ack.get("clientMessageId").asText()).isEqualTo("local-9");
        verify(sessionRegistry, never()).sendTo(eq(BOB), any());
        verify(messageService, never()).saveMessage(any());
        verify(pushNotificationService, never()).notifyIncomingMessage(any(), any());
    }

    @Test
    void typingToABlockerIsDropped() throws Exception {
        when(contactService.isBlockedBy(BOB, ALICE)).thenReturn(true);

        chat("{\"type\":\"TYPING\",\"recipientPhoneNumber\":\"" + BOB + "\"}");

        verify(sessionRegistry, never()).sendTo(any(), any());
    }

    @Test
    void clientCannotForgeSentAck() throws Exception {
        chat("{\"type\":\"SENT\",\"recipientPhoneNumber\":\"" + BOB + "\",\"id\":\"x\"}");

        verify(sessionRegistry, never()).sendTo(any(), any());
        verify(messageService, never()).saveMessage(any());
    }

    @Test
    void existingFramesSerializeWithoutTheNewField() throws Exception {
        SocketMessage typing = new SocketMessage(null, MessageType.TYPING, ALICE, BOB, null, null, Instant.EPOCH);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(typing));

        assertThat(json.has("clientMessageId")).isFalse();
        assertThat(json.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("id", "type", "senderPhoneNumber", "recipientPhoneNumber", "payload", "callId", "timestamp");
    }

    private void chat(String json) throws Exception {
        handler.handleTextMessage(aliceSession, new TextMessage(json));
    }

    private JsonNode parse(TextMessage frame) {
        try {
            return objectMapper.readTree(frame.getPayload());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
