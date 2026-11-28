package org.uj777.websocket;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

// In-memory call state. Single reads/writes are thread-safe; check-then-act sequences (busy check + create,
// accept + reject the callee's other rings) are made atomic by CallSignalingRouter synchronizing on this registry.
@Component
public class CallRegistry {

    private final ConcurrentHashMap<String, CallState> calls = new ConcurrentHashMap<>();

    public boolean exists(String callId) {
        return calls.containsKey(callId);
    }

    public CallState create(String callId, String callerPhoneNumber, String calleePhoneNumber) {
        return create(callId, callerPhoneNumber, calleePhoneNumber, null, false);
    }

    public CallState create(String callId, String callerPhoneNumber, String calleePhoneNumber, String requestPayload, boolean suppressed) {
        CallState call = CallState.builder()
                .callId(callId)
                .callerPhoneNumber(callerPhoneNumber)
                .calleePhoneNumber(calleePhoneNumber)
                .requestPayload(requestPayload)
                .suppressed(suppressed)
                .status(CallStatus.RINGING)
                .createdAt(Instant.now())
                .build();
        calls.put(callId, call);
        return call;
    }

    public Optional<CallState> get(String callId) {
        return Optional.ofNullable(calls.get(callId));
    }

    // Removes and returns the call, cancelling its ring timeout. Empty if someone else already removed it,
    // which is how concurrent end/timeout/disconnect paths avoid notifying the same peer twice.
    public Optional<CallState> remove(String callId) {
        CallState removed = calls.remove(callId);
        if (removed != null) {
            removed.cancelRingTimeout();
        }
        return Optional.ofNullable(removed);
    }

    public List<CallState> findAllInvolving(String phoneNumber) {
        return calls.values().stream()
                .filter(call -> call.hasParticipant(phoneNumber))
                .toList();
    }

    public List<CallState> findRingingFor(String calleePhoneNumber) {
        return calls.values().stream()
                .filter(call -> call.getStatus() == CallStatus.RINGING && !call.isSuppressed()
                        && call.getCalleePhoneNumber().equals(calleePhoneNumber))
                .toList();
    }

    public boolean isInAnyCall(String phoneNumber) {
        return calls.values().stream().anyMatch(call -> call.hasParticipant(phoneNumber));
    }

    public boolean isInActiveCall(String phoneNumber) {
        return calls.values().stream()
                .anyMatch(call -> call.getStatus() == CallStatus.ACTIVE && call.hasParticipant(phoneNumber));
    }
}
