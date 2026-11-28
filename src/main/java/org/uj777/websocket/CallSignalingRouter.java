package org.uj777.websocket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.uj777.dto.message.MessageType;
import org.uj777.dto.message.SocketMessage;
import org.uj777.service.ContactService;
import org.uj777.service.PushNotificationService;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

// 1:1 call signaling. Only CALL_REQUEST names a recipient; every later frame is routed to the other participant
// recorded in CallState, so a client can never redirect signaling by lying about recipientPhoneNumber.
@Slf4j
@Component
@RequiredArgsConstructor
public class CallSignalingRouter {

    static final String BUSY = "busy";
    static final String MISSED = "missed";
    static final String CALLEE_OFFLINE = "callee offline";
    static final String PEER_DISCONNECTED = "peer disconnected";

    private final CallRegistry callRegistry;
    private final SocketMessenger messenger;
    private final ContactService contactService;
    private final PushNotificationService pushNotificationService;
    private final TaskScheduler taskScheduler;

    @Value("${calls.ring-timeout-seconds:45}")
    private long ringTimeoutSeconds;

    // callId is always client-generated (a UUID minted by the caller) so both sides know it before the server does any work
    public void handleCallRequest(String callerPhoneNumber, SocketMessage incoming) {
        String callId = incoming.callId();
        String calleePhoneNumber = incoming.recipientPhoneNumber();
        if (callId == null || calleePhoneNumber == null) {
            log.info("Rejected CALL_REQUEST from {}: missing callId or recipientPhoneNumber", callerPhoneNumber);
            return;
        }
        if (calleePhoneNumber.equals(callerPhoneNumber)) {
            log.info("Rejected CALL_REQUEST from {}: cannot call yourself", callerPhoneNumber);
            return;
        }
        if (contactService.isBlockedBy(calleePhoneNumber, callerPhoneNumber)) {
            // indistinguishable from an offline callee for the caller; the callee is never rung or pushed
            log.info("CALL_REQUEST {} from {} to {}: blocked by callee", callId, callerPhoneNumber, calleePhoneNumber);
            messenger.relay(MessageType.CALL_END, calleePhoneNumber, callerPhoneNumber, CALLEE_OFFLINE, callId);
            return;
        }

        CallState call;
        // the busy checks and the create must be one atomic step, or two simultaneous calls to the same idle
        // callee could both pass the check
        synchronized (callRegistry) {
            if (callRegistry.exists(callId)) {
                log.info("Rejected CALL_REQUEST from {}: callId already in use: {}", callerPhoneNumber, callId);
                return;
            }
            if (callRegistry.isInAnyCall(callerPhoneNumber) || callRegistry.isInActiveCall(calleePhoneNumber)) {
                log.info("CALL_REQUEST {} from {} to {}: busy", callId, callerPhoneNumber, calleePhoneNumber);
                messenger.relay(MessageType.CALL_REJECT, calleePhoneNumber, callerPhoneNumber, BUSY, callId);
                return;
            }
            // registered before relaying, not after -- otherwise a callee fast enough to reply before this
            // method returns could have its CALL_ACCEPT rejected as "call not found" (a real race hit in testing)
            call = callRegistry.create(callId, callerPhoneNumber, calleePhoneNumber);
            call.setRingTimeout(taskScheduler.schedule(() -> onRingTimeout(callId),
                    Instant.now().plus(Duration.ofSeconds(ringTimeoutSeconds))));
        }

        boolean rung = messenger.relay(MessageType.CALL_REQUEST, callerPhoneNumber, calleePhoneNumber, incoming.payload(), callId);
        if (!rung) {
            callRegistry.remove(callId);
            log.info("CALL_REQUEST {} from {} to {}: callee offline, call not started", callId, callerPhoneNumber, calleePhoneNumber);
            pushNotificationService.notifyIncomingCall(calleePhoneNumber, callerPhoneNumber, callId);
            messenger.relay(MessageType.CALL_END, calleePhoneNumber, callerPhoneNumber, CALLEE_OFFLINE, callId);
        }
    }

    public void handleCallAccept(String calleePhoneNumber, SocketMessage incoming) {
        List<CallState> displaced;
        CallState call;
        synchronized (callRegistry) {
            call = requireCallee(incoming.callId(), calleePhoneNumber, MessageType.CALL_ACCEPT);
            if (call == null) return;
            call.setStatus(CallStatus.ACTIVE);
            call.cancelRingTimeout();
            // once in a call the callee is busy: any other call still ringing them is turned away now, rather
            // than staying acceptable and putting them in two calls at once
            displaced = callRegistry.findRingingFor(calleePhoneNumber).stream()
                    .filter(other -> !other.getCallId().equals(call.getCallId()))
                    .toList();
            displaced.forEach(other -> callRegistry.remove(other.getCallId()));
        }

        messenger.relay(MessageType.CALL_ACCEPT, calleePhoneNumber, call.getCallerPhoneNumber(), null, call.getCallId());
        displaced.forEach(other ->
                messenger.relay(MessageType.CALL_REJECT, calleePhoneNumber, other.getCallerPhoneNumber(), BUSY, other.getCallId()));
    }

    public void handleCallReject(String calleePhoneNumber, SocketMessage incoming) {
        CallState call;
        synchronized (callRegistry) {
            call = requireCallee(incoming.callId(), calleePhoneNumber, MessageType.CALL_REJECT);
            if (call == null) return;
            callRegistry.remove(call.getCallId());
        }
        messenger.relay(MessageType.CALL_REJECT, calleePhoneNumber, call.getCallerPhoneNumber(), incoming.payload(), call.getCallId());
    }

    // offer/answer/ice-candidate: the server never inspects the payload, it's an opaque relay between the two participants
    public void handleSignalRelay(String senderPhoneNumber, SocketMessage incoming) {
        CallState call = requireParticipant(incoming.callId(), senderPhoneNumber, incoming.type());
        if (call == null) return;
        messenger.relay(incoming.type(), senderPhoneNumber, call.otherParticipant(senderPhoneNumber), incoming.payload(), call.getCallId());
    }

    public void handleCallEnd(String senderPhoneNumber, SocketMessage incoming) {
        CallState call = requireParticipant(incoming.callId(), senderPhoneNumber, MessageType.CALL_END);
        if (call == null) return;
        if (callRegistry.remove(call.getCallId()).isPresent()) {
            messenger.relay(MessageType.CALL_END, senderPhoneNumber, call.otherParticipant(senderPhoneNumber), incoming.payload(), call.getCallId());
        }
    }

    // Every call the user is part of ends, ringing or active, and each peer is told. A user can be in several
    // (e.g. one active call plus a ring that hasn't been displaced yet); ending only one would leak the rest.
    public void handleDisconnect(String phoneNumber) {
        for (CallState call : callRegistry.findAllInvolving(phoneNumber)) {
            if (callRegistry.remove(call.getCallId()).isPresent()) {
                messenger.relay(MessageType.CALL_END, phoneNumber, call.otherParticipant(phoneNumber), PEER_DISCONNECTED, call.getCallId());
            }
        }
    }

    void onRingTimeout(String callId) {
        Optional<CallState> expired;
        synchronized (callRegistry) {
            expired = callRegistry.get(callId)
                    .filter(call -> call.getStatus() == CallStatus.RINGING)
                    .flatMap(call -> callRegistry.remove(callId));
        }
        expired.ifPresent(call -> {
            log.info("Call {} from {} to {} not answered within {}s", callId, call.getCallerPhoneNumber(),
                    call.getCalleePhoneNumber(), ringTimeoutSeconds);
            messenger.relay(MessageType.CALL_END, call.getCalleePhoneNumber(), call.getCallerPhoneNumber(), MISSED, callId);
            // stops the ringing UI on the callee's side too, if they're connected
            messenger.relay(MessageType.CALL_END, call.getCallerPhoneNumber(), call.getCalleePhoneNumber(), MISSED, callId);
        });
    }

    private CallState requireCallee(String callId, String phoneNumber, MessageType type) {
        CallState call = requireParticipant(callId, phoneNumber, type);
        if (call == null) return null;
        if (!call.getCalleePhoneNumber().equals(phoneNumber) || call.getStatus() != CallStatus.RINGING) {
            log.info("Rejected {} from {} for call {}: not the callee or call not ringing", type, phoneNumber, callId);
            return null;
        }
        return call;
    }

    private CallState requireParticipant(String callId, String phoneNumber, MessageType type) {
        if (callId == null) {
            log.info("Rejected {} from {}: missing callId", type, phoneNumber);
            return null;
        }
        Optional<CallState> call = callRegistry.get(callId);
        if (call.isEmpty() || !call.get().hasParticipant(phoneNumber)) {
            log.info("Rejected {} from {} for call {}: call not found or not a participant", type, phoneNumber, callId);
            return null;
        }
        return call.get();
    }
}
