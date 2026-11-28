package org.uj777.websocket;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.concurrent.ScheduledFuture;

@Getter
@Builder
public class CallState {
    private final String callId;
    private final String callerPhoneNumber;
    private final String calleePhoneNumber;
    private final Instant createdAt;
    @Setter
    private CallStatus status;
    // fires CALL_END "missed" if the call is still RINGING when it runs; cancelled on accept/reject/end
    @Setter
    private ScheduledFuture<?> ringTimeout;

    public boolean hasParticipant(String phoneNumber) {
        return callerPhoneNumber.equals(phoneNumber) || calleePhoneNumber.equals(phoneNumber);
    }

    public String otherParticipant(String phoneNumber) {
        if (callerPhoneNumber.equals(phoneNumber)) return calleePhoneNumber;
        if (calleePhoneNumber.equals(phoneNumber)) return callerPhoneNumber;
        throw new IllegalStateException("Phone number is not a participant in this call");
    }

    public void cancelRingTimeout() {
        if (ringTimeout != null) {
            ringTimeout.cancel(false);
        }
    }
}
