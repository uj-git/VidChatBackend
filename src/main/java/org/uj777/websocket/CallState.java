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
    // the CALL_REQUEST payload (e.g. audio/video), kept so the ring can be replayed when an offline callee connects
    private final String requestPayload;
    // A call from someone the callee has blocked. It exists only on the caller's side: it rings until the timeout
    // and ends as "missed", exactly like a call to an unavailable callee, but the callee is never rung, pushed or
    // told anything, and is not treated as a participant (it can't be accepted, doesn't make them busy, and their
    // disconnect doesn't end it).
    private final boolean suppressed;
    @Setter
    private CallStatus status;
    // fires CALL_END "missed" if the call is still RINGING when it runs; cancelled on accept/reject/end
    @Setter
    private ScheduledFuture<?> ringTimeout;

    public boolean hasParticipant(String phoneNumber) {
        return callerPhoneNumber.equals(phoneNumber) || (!suppressed && calleePhoneNumber.equals(phoneNumber));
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
