package org.uj777.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.uj777.service.ContactService;
import org.uj777.service.PushNotificationService;
import org.uj777.service.UserService;
import org.uj777.dto.message.SocketErrorCode;

import java.time.Instant;
import java.util.concurrent.ScheduledFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CallSignalingRouterTest {

    private static final String A = "+910000000001";
    private static final String B = "+910000000002";
    private static final String C = "+910000000003";

    private CallRegistry callRegistry;
    private SocketMessenger messenger;
    private ScheduledFuture<?> timer;
    private CallSignalingRouter router;
    private UserService userService;
    private ContactService contactService;
    private PushNotificationService pushNotificationService;

    @BeforeEach
    void setUp() {
        callRegistry = new CallRegistry();
        messenger = mock(SocketMessenger.class);
        when(messenger.relay(any(), any(), any(), any(), any())).thenReturn(true);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        timer = mock(ScheduledFuture.class);
        doReturn(timer).when(scheduler).schedule(any(Runnable.class), any(Instant.class));
        userService = mock(UserService.class);
        when(userService.isRegistered(anyString())).thenReturn(true);
        contactService = mock(ContactService.class);
        pushNotificationService = mock(PushNotificationService.class);
        router = new CallSignalingRouter(callRegistry, messenger, contactService,
                pushNotificationService, userService, scheduler);
        ReflectionTestUtils.setField(router, "ringTimeoutSeconds", 45L);
    }

    @Test
    void callingYourselfIsRejectedAndNothingIsRegistered() {
        router.handleCallRequest(A, request("c1", A));

        assertThat(callRegistry.exists("c1")).isFalse();
        verify(messenger, never()).relay(any(), any(), any(), any(), any());
        verify(messenger).sendError(A, SocketErrorCode.SELF_RECIPIENT, null, "c1");
    }

    @Test
    void callingAnUnregisteredNumberIsAnError() {
        when(userService.isRegistered(C)).thenReturn(false);

        router.handleCallRequest(A, request("c1", C));

        verify(messenger).sendError(A, SocketErrorCode.UNKNOWN_RECIPIENT, null, "c1");
        assertThat(callRegistry.exists("c1")).isFalse();
    }

    @Test
    void callerAcceptingTheirOwnCallIsAnInvalidState() {
        router.handleCallRequest(A, request("c1", B));

        router.handleCallAccept(A, frame(MessageType.CALL_ACCEPT, "c1"));

        verify(messenger).sendError(A, SocketErrorCode.INVALID_CALL_STATE, null, "c1");
        assertThat(callRegistry.get("c1").orElseThrow().getStatus()).isEqualTo(CallStatus.RINGING);
    }

    @Test
    void calleeInAnActiveCallGetsTheCallerABusyReject() {
        startActiveCall("c1", A, B);

        router.handleCallRequest(C, request("c2", B));

        verify(messenger).relay(MessageType.CALL_REJECT, B, C, "busy", "c2");
        verify(messenger, never()).relay(eq(MessageType.CALL_REQUEST), eq(C), eq(B), any(), eq("c2"));
        assertThat(callRegistry.exists("c2")).isFalse();
    }

    @Test
    void callerAlreadyInACallGetsBusy() {
        startActiveCall("c1", A, B);

        router.handleCallRequest(A, request("c2", C));

        verify(messenger).relay(MessageType.CALL_REJECT, C, A, "busy", "c2");
        assertThat(callRegistry.exists("c2")).isFalse();
    }

    @Test
    void acceptingOneCallTurnsAwayOtherCallsStillRingingTheCallee() {
        router.handleCallRequest(A, request("c1", B));
        router.handleCallRequest(C, request("c2", B));

        router.handleCallAccept(B, frame(MessageType.CALL_ACCEPT, "c1"));

        verify(messenger).relay(MessageType.CALL_ACCEPT, B, A, null, "c1");
        verify(messenger).relay(MessageType.CALL_REJECT, B, C, "busy", "c2");
        assertThat(callRegistry.exists("c2")).isFalse();
        assertThat(callRegistry.get("c1").orElseThrow().getStatus()).isEqualTo(CallStatus.ACTIVE);
    }

    @Test
    void signalingFramesNeedNoRecipientAndGoToTheOtherParticipant() {
        startActiveCall("c1", A, B);

        router.handleSignalRelay(B, new SocketMessage(null, MessageType.ANSWER, null, null, "sdp", "c1", null));

        verify(messenger).relay(MessageType.ANSWER, B, A, "sdp", "c1");
    }

    @Test
    void unansweredCallTimesOutAsMissedForBothSides() {
        router.handleCallRequest(A, request("c1", B));

        router.onRingTimeout("c1");

        verify(messenger).relay(MessageType.CALL_END, B, A, "missed", "c1");
        verify(messenger).relay(MessageType.CALL_END, A, B, "missed", "c1");
        assertThat(callRegistry.exists("c1")).isFalse();
    }

    @Test
    void ringTimeoutIsANoOpOnceTheCallWasAccepted() {
        startActiveCall("c1", A, B);

        router.onRingTimeout("c1");

        verify(messenger, never()).relay(eq(MessageType.CALL_END), anyString(), anyString(), anyString(), anyString());
        assertThat(callRegistry.exists("c1")).isTrue();
        verify(timer).cancel(false);
    }

    @Test
    void disconnectEndsEveryCallTheUserIsPartOfAndNotifiesEachPeer() {
        callRegistry.create("c1", A, B).setStatus(CallStatus.ACTIVE);
        callRegistry.create("c2", C, B);

        router.handleDisconnect(B);

        verify(messenger).relay(MessageType.CALL_END, B, A, "peer disconnected", "c1");
        verify(messenger).relay(MessageType.CALL_END, B, C, "peer disconnected", "c2");
        assertThat(callRegistry.findAllInvolving(B)).isEmpty();
    }

    @Test
    void nonParticipantCannotEndSomeoneElsesCall() {
        startActiveCall("c1", A, B);

        router.handleCallEnd(C, frame(MessageType.CALL_END, "c1"));

        assertThat(callRegistry.exists("c1")).isTrue();
        verify(messenger, never()).relay(eq(MessageType.CALL_END), any(), any(), isNull(), any());
        verify(messenger).sendError(C, SocketErrorCode.CALL_NOT_FOUND, null, "c1");
    }

    @Test
    void signalingOnAnUnknownCallIsAnError() {
        router.handleSignalRelay(A, new SocketMessage(null, MessageType.OFFER, null, null, "sdp", "nope", null));

        verify(messenger).sendError(A, SocketErrorCode.CALL_NOT_FOUND, null, "nope");
    }

    @Test
    void offlineCalleeKeepsRingingGetsAPushAndIsReplayedOnConnect() {
        when(messenger.relay(eq(MessageType.CALL_REQUEST), any(), eq(B), any(), any())).thenReturn(false);

        router.handleCallRequest(A, new SocketMessage(null, MessageType.CALL_REQUEST, null, B, "video", "c1", null));

        assertThat(callRegistry.get("c1").orElseThrow().getStatus()).isEqualTo(CallStatus.RINGING);
        verify(pushNotificationService).notifyIncomingCall(B, A, "c1");
        verify(messenger, never()).relay(eq(MessageType.CALL_END), any(), any(), any(), any());

        router.replayRinging(B);

        verify(messenger, times(2)).relay(MessageType.CALL_REQUEST, A, B, "video", "c1");
    }

    @Test
    void blockedCallerGetsASuppressedCallThatOnlyEverEndsAsMissed() {
        when(contactService.isBlockedBy(B, A)).thenReturn(true);

        router.handleCallRequest(A, request("c1", B));
        router.replayRinging(B);
        router.handleCallAccept(B, frame(MessageType.CALL_ACCEPT, "c1"));
        router.handleDisconnect(B);

        verify(messenger, never()).relay(eq(MessageType.CALL_REQUEST), any(), any(), any(), any());
        verify(pushNotificationService, never()).notifyIncomingCall(any(), any(), any());
        verify(messenger).sendError(B, SocketErrorCode.CALL_NOT_FOUND, null, "c1"); // callee can't see it
        assertThat(callRegistry.exists("c1")).isTrue();                              // nor end it by disconnecting

        router.onRingTimeout("c1");

        verify(messenger).relay(MessageType.CALL_END, B, A, "missed", "c1");
        verify(messenger, never()).relay(eq(MessageType.CALL_END), eq(A), eq(B), any(), any());
    }

    @Test
    void blockedCallerIsNotToldTheCalleeIsBusy() {
        startActiveCall("c1", C, B);
        when(contactService.isBlockedBy(B, A)).thenReturn(true);

        router.handleCallRequest(A, request("c2", B));

        verify(messenger, never()).relay(eq(MessageType.CALL_REJECT), any(), eq(A), any(), any());
        assertThat(callRegistry.exists("c2")).isTrue();
    }

    private void startActiveCall(String callId, String caller, String callee) {
        router.handleCallRequest(caller, request(callId, callee));
        router.handleCallAccept(callee, frame(MessageType.CALL_ACCEPT, callId));
    }

    private SocketMessage request(String callId, String callee) {
        return new SocketMessage(null, MessageType.CALL_REQUEST, null, callee, null, callId, null);
    }

    private SocketMessage frame(MessageType type, String callId) {
        return new SocketMessage(null, type, null, null, null, callId, null);
    }
}
