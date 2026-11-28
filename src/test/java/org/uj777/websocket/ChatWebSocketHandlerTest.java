package org.uj777.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.uj777.dto.message.SocketErrorCode;
import org.uj777.service.PresenceService;

import java.util.HashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatWebSocketHandlerTest {

    private static final String ALICE = "+910000000001";

    private SocketMessenger messenger;
    private ChatMessageRouter chatRouter;
    private CallSignalingRouter callRouter;
    private ChatWebSocketHandler handler;
    private WebSocketSession session;

    @BeforeEach
    void setUp() {
        messenger = mock(SocketMessenger.class);
        chatRouter = mock(ChatMessageRouter.class);
        callRouter = mock(CallSignalingRouter.class);
        handler = new ChatWebSocketHandler(new WebSocketSessionRegistry(), messenger, chatRouter, callRouter,
                mock(PresenceService.class), new ObjectMapper().registerModule(new JavaTimeModule()));
        ReflectionTestUtils.setField(handler, "maxPayloadLength", 10);
        session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("phoneNumber", ALICE);
        when(session.getAttributes()).thenReturn(attributes);
    }

    @Test
    void nonJsonFrameIsAnsweredWithMalformedFrame() {
        handle("not json");
        handle("[1,2]");

        verify(messenger, times(2)).sendError(ALICE, SocketErrorCode.MALFORMED_FRAME, null, null);
    }

    @Test
    void unknownOrMissingTypeIsAnsweredWithTheOffendingIds() {
        handle("{\"type\":\"NOPE\",\"id\":\"m1\",\"callId\":\"c1\"}");
        handle("{\"id\":\"m2\"}");

        verify(messenger).sendError(ALICE, SocketErrorCode.UNKNOWN_TYPE, "m1", "c1");
        verify(messenger).sendError(ALICE, SocketErrorCode.UNKNOWN_TYPE, "m2", null);
    }

    @Test
    void oversizedPayloadIsAnErrorAndNeverReachesARouter() {
        handle("{\"type\":\"CHAT\",\"id\":\"m1\",\"recipientPhoneNumber\":\"+910000000002\",\"payload\":\"01234567890\"}");

        verify(messenger).sendError(ALICE, SocketErrorCode.PAYLOAD_TOO_LARGE, "m1", null);
        verifyNoInteractions(chatRouter);
    }

    @Test
    void clientCannotSendServerGeneratedTypes() {
        handle("{\"type\":\"SENT\",\"id\":\"m1\"}");
        handle("{\"type\":\"DELIVERED\",\"id\":\"m1\"}");
        handle("{\"type\":\"ERROR\"}");

        verify(messenger, times(2)).sendError(ALICE, SocketErrorCode.SERVER_GENERATED_ONLY, "m1", null);
        verify(messenger).sendError(ALICE, SocketErrorCode.SERVER_GENERATED_ONLY, null, null);
        verifyNoInteractions(chatRouter, callRouter);
    }

    @Test
    void validFramesAreDispatched() {
        handle("{\"type\":\"CHAT\",\"id\":\"m1\",\"recipientPhoneNumber\":\"+910000000002\",\"payload\":\"hi\"}");
        handle("{\"type\":\"ICE_CANDIDATE\",\"callId\":\"c1\",\"payload\":\"cand\"}");

        verify(chatRouter).handleChat(any(), any());
        verify(callRouter).handleSignalRelay(any(), any());
    }

    private void handle(String json) {
        handler.handleTextMessage(session, new TextMessage(json));
    }
}
