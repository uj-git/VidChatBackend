package org.uj777.websocket;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class CallRegistry {

    private final ConcurrentHashMap<String, CallState> calls = new ConcurrentHashMap<>();

    public boolean exists(String callId) {
        return calls.containsKey(callId);
    }

    public CallState create(String callId, String callerPhoneNumber, String calleePhoneNumber) {
        CallState call = CallState.builder()
                .callId(callId)
                .callerPhoneNumber(callerPhoneNumber)
                .calleePhoneNumber(calleePhoneNumber)
                .status(CallStatus.RINGING)
                .createdAt(Instant.now())
                .build();
        calls.put(callId, call);
        return call;
    }

    public Optional<CallState> get(String callId) {
        return Optional.ofNullable(calls.get(callId));
    }

    public void remove(String callId) {
        calls.remove(callId);
    }

    public Optional<CallState> findActiveCallInvolving(String phoneNumber) {
        return calls.values().stream()
                .filter(call -> call.hasParticipant(phoneNumber))
                .findFirst();
    }
}
