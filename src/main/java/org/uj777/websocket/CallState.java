package org.uj777.websocket;

import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

@Getter
@Builder
public class CallState {
    private final String callId;
    private final String callerPhoneNumber;
    private final String calleePhoneNumber;
    private final Instant createdAt;
    private CallStatus status;

    public void setStatus(CallStatus status) {
        this.status = status;
    }

    public boolean hasParticipant(String phoneNumber) {
        return callerPhoneNumber.equals(phoneNumber) || calleePhoneNumber.equals(phoneNumber);
    }

    public String otherParticipant(String phoneNumber) {
        if (callerPhoneNumber.equals(phoneNumber)) return calleePhoneNumber;
        if (calleePhoneNumber.equals(phoneNumber)) return callerPhoneNumber;
        throw new IllegalStateException("Phone number is not a participant in this call");
    }
}
