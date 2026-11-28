package org.uj777.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.uj777.integration.TestClient.type;

class CallIntegrationTest extends IntegrationTestBase {

    @Test
    void happyPathRelaysEverySignalWithoutRecipientFieldsAfterTheRequest() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob)) {
            String callId = UUID.randomUUID().toString();
            a.send(a.frame("CALL_REQUEST").put("callId", callId).put("recipientPhoneNumber", bob.phoneNumber()).put("payload", "video"));
            assertThat(b.waitFor(type("CALL_REQUEST", "callId", callId)).get("payload").asText()).isEqualTo("video");

            b.send(b.frame("CALL_ACCEPT").put("callId", callId));
            assertThat(a.waitFor(type("CALL_ACCEPT", "callId", callId))).isNotNull();
            a.send(a.frame("OFFER").put("callId", callId).put("payload", "sdp-offer"));
            assertThat(b.waitFor(type("OFFER", "callId", callId)).get("payload").asText()).isEqualTo("sdp-offer");
            b.send(b.frame("ANSWER").put("callId", callId).put("payload", "sdp-answer"));
            assertThat(a.waitFor(type("ANSWER", "callId", callId)).get("payload").asText()).isEqualTo("sdp-answer");
            b.send(b.frame("ICE_CANDIDATE").put("callId", callId).put("payload", "cand"));
            assertThat(a.waitFor(type("ICE_CANDIDATE", "callId", callId))).isNotNull();

            a.send(a.frame("CALL_END").put("callId", callId));
            assertThat(b.waitFor(type("CALL_END", "callId", callId))).isNotNull();
            // the call is gone: further signaling is an error, not a relay
            b.send(b.frame("ICE_CANDIDATE").put("callId", callId).put("payload", "late"));
            assertThat(b.waitFor(type("ERROR", "callId", callId)).get("payload").asText()).isEqualTo("CALL_NOT_FOUND");
        }
    }

    @Test
    void busyCalleeAndSelfCallAreRejected() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        TestClient.User carol = newUser("carol");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob);
             TestClient.Socket c = client().connect(carol)) {
            String call1 = startCall(a, b, bob);

            String call2 = UUID.randomUUID().toString();
            c.send(c.frame("CALL_REQUEST").put("callId", call2).put("recipientPhoneNumber", bob.phoneNumber()));
            JsonNode busy = c.waitFor(type("CALL_REJECT", "callId", call2));
            assertThat(busy.get("payload").asText()).isEqualTo("busy");
            assertThat(b.expectNone(type("CALL_REQUEST", "callId", call2), 500)).isTrue();

            String self = UUID.randomUUID().toString();
            c.send(c.frame("CALL_REQUEST").put("callId", self).put("recipientPhoneNumber", carol.phoneNumber()));
            assertThat(c.waitFor(type("ERROR", "callId", self)).get("payload").asText()).isEqualTo("SELF_RECIPIENT");

            a.send(a.frame("CALL_END").put("callId", call1));
        }
    }

    @Test
    void unansweredCallEndsAsMissedAfterTheRingTimeout() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob)) {
            String callId = UUID.randomUUID().toString();
            a.send(a.frame("CALL_REQUEST").put("callId", callId).put("recipientPhoneNumber", bob.phoneNumber()));
            assertThat(b.waitFor(type("CALL_REQUEST", "callId", callId))).isNotNull();

            JsonNode missed = a.waitFor(type("CALL_END", "callId", callId), RING_TIMEOUT_SECONDS * 1000 + 2000);
            assertThat(missed.get("payload").asText()).isEqualTo("missed");
            assertThat(b.waitFor(type("CALL_END", "callId", callId)).get("payload").asText()).isEqualTo("missed");
        }
    }

    @Test
    void offlineCalleeIsRungWhenTheyConnect() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice)) {
            String callId = UUID.randomUUID().toString();
            a.send(a.frame("CALL_REQUEST").put("callId", callId).put("recipientPhoneNumber", bob.phoneNumber()).put("payload", "audio"));
            assertThat(a.expectNone(type("CALL_END", "callId", callId), 500)).isTrue();

            try (TestClient.Socket b = client().connect(bob)) {
                assertThat(b.waitFor(type("CALL_REQUEST", "callId", callId)).get("payload").asText()).isEqualTo("audio");
                b.send(b.frame("CALL_ACCEPT").put("callId", callId));
                assertThat(a.waitFor(type("CALL_ACCEPT", "callId", callId))).isNotNull();
            }
            // bob's socket closed mid-call: alice is told
            assertThat(a.waitFor(type("CALL_END", "callId", callId)).get("payload").asText()).isEqualTo("peer disconnected");
        }
    }

    @Test
    void disconnectEndsEveryCallTheUserIsInAndNotifiesEachPeer() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        TestClient.User carol = newUser("carol");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket c = client().connect(carol)) {
            TestClient.Socket b = client().connect(bob);
            String active = startCall(a, b, bob);
            // carol rings bob while he's mid-call: busy, so nothing is left ringing
            String ringing = UUID.randomUUID().toString();
            c.send(c.frame("CALL_REQUEST").put("callId", ringing).put("recipientPhoneNumber", bob.phoneNumber()));
            c.waitFor(type("CALL_REJECT", "callId", ringing));

            b.close();

            assertThat(a.waitFor(type("CALL_END", "callId", active)).get("payload").asText()).isEqualTo("peer disconnected");
            a.send(a.frame("OFFER").put("callId", active).put("payload", "sdp"));
            assertThat(a.waitFor(type("ERROR", "callId", active)).get("payload").asText()).isEqualTo("CALL_NOT_FOUND");
        }
    }

    private String startCall(TestClient.Socket caller, TestClient.Socket callee, TestClient.User calleeUser) {
        String callId = UUID.randomUUID().toString();
        caller.send(caller.frame("CALL_REQUEST").put("callId", callId).put("recipientPhoneNumber", calleeUser.phoneNumber()));
        assertThat(callee.waitFor(type("CALL_REQUEST", "callId", callId))).isNotNull();
        callee.send(callee.frame("CALL_ACCEPT").put("callId", callId));
        assertThat(caller.waitFor(type("CALL_ACCEPT", "callId", callId))).isNotNull();
        return callId;
    }
}
