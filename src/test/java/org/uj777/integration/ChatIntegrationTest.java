package org.uj777.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.uj777.integration.TestClient.encode;
import static org.uj777.integration.TestClient.type;

class ChatIntegrationTest extends IntegrationTestBase {

    @Test
    void liveChatIsAckedRoutedDeliveredAndSeen() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob)) {
            String id = a.chat(bob, "hello");

            JsonNode sent = a.waitFor(type("SENT", "id", id));
            JsonNode atBob = b.waitFor(type("CHAT", "id", id));
            JsonNode delivered = a.waitFor(type("DELIVERED", "id", id));

            assertThat(sent).isNotNull();
            assertThat(atBob.get("senderPhoneNumber").asText()).isEqualTo(alice.phoneNumber());
            assertThat(atBob.get("payload").asText()).isEqualTo("hello");
            assertThat(delivered).isNotNull();
            assertThat(statusOf(alice, bob, id)).isEqualTo("DELIVERED");

            b.send(b.frame("SEEN").put("id", id));
            JsonNode seen = a.waitFor(type("SEEN", "id", id));
            assertThat(seen.get("senderPhoneNumber").asText()).isEqualTo(bob.phoneNumber());
            assertThat(statusOf(alice, bob, id)).isEqualTo("SEEN");

            // only the recipient can mark it seen
            a.send(a.frame("SEEN").put("id", id));
            assertThat(a.waitFor(type("ERROR", "id", id)).get("payload").asText()).isEqualTo("SEEN_REJECTED");
        }
    }

    @Test
    void offlineMessagesAreReplayedInOrderOnConnectAndSenderGetsDelivered() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice)) {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                String id = a.chat(bob, "queued " + i);
                assertThat(a.waitFor(type("SENT", "id", id))).isNotNull();
                ids.add(id);
            }
            assertThat(a.expectNone(type("DELIVERED"), 300)).isTrue();

            try (TestClient.Socket b = client().connect(bob)) {
                List<String> received = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    received.add(b.waitFor(type("CHAT")).get("id").asText());
                }
                assertThat(received).containsExactlyElementsOf(ids);
                for (String id : ids) {
                    assertThat(a.waitFor(type("DELIVERED", "id", id))).isNotNull();
                }
            }
            assertThat(statusOf(alice, bob, ids.get(2))).isEqualTo("DELIVERED");
        }
    }

    @Test
    void retryWithTheSameIdIsReAckedButNotDeliveredTwice() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob)) {
            String id = UUID.randomUUID().toString();
            a.send(a.frame("CHAT").put("id", id).put("recipientPhoneNumber", bob.phoneNumber()).put("payload", "once"));
            assertThat(b.waitFor(type("CHAT", "id", id))).isNotNull();
            a.waitFor(type("SENT", "id", id));

            a.send(a.frame("CHAT").put("id", id).put("recipientPhoneNumber", bob.phoneNumber()).put("payload", "once"));

            assertThat(a.waitFor(type("SENT", "id", id))).isNotNull();
            assertThat(b.expectNone(type("CHAT", "id", id), 700)).isTrue();
            assertThat(history(alice, bob)).filteredOn(m -> m.get("id").asText().equals(id)).hasSize(1);

            // a different sender reusing the id is rejected and can't overwrite it
            TestClient.User mallory = newUser("mallory");
            try (TestClient.Socket m = client().connect(mallory)) {
                m.send(m.frame("CHAT").put("id", id).put("recipientPhoneNumber", bob.phoneNumber()).put("payload", "hijack"));
                assertThat(m.waitFor(type("ERROR", "id", id)).get("payload").asText()).isEqualTo("ID_CONFLICT");
            }
            assertThat(history(alice, bob)).filteredOn(msg -> msg.get("id").asText().equals(id))
                    .extracting(msg -> msg.get("payload").asText()).containsExactly("once");
        }
    }

    @Test
    void blockedSenderSeesSentButNothingIsDeliveredOrStored() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        TestClient api = client();
        long contactId = api.request("POST", "/contacts", bob.token(), "{\"identifier\":\"" + alice.phoneNumber() + "\"}")
                .body().get("contactId").asLong();
        api.request("PATCH", "/contacts/" + contactId + "/block", bob.token(), null);

        try (TestClient.Socket a = client().connect(alice); TestClient.Socket b = client().connect(bob)) {
            String id = a.chat(bob, "you there?");
            a.send(a.frame("TYPING").put("recipientPhoneNumber", bob.phoneNumber()));

            assertThat(a.waitFor(type("SENT", "id", id))).isNotNull();
            assertThat(a.expectNone(type("DELIVERED"), 700)).isTrue();
            assertThat(b.expectNone(f -> true, 300)).isTrue();
            assertThat(history(alice, bob)).isEmpty();
        }
    }

    @Test
    void invalidFramesGetErrorFrames() {
        TestClient.User alice = newUser("alice");
        try (TestClient.Socket a = client().connect(alice)) {
            String unknownId = UUID.randomUUID().toString();
            a.send(a.frame("CHAT").put("id", unknownId).put("recipientPhoneNumber", "+910000000999").put("payload", "?"));
            a.send(a.frame("CHAT").put("recipientPhoneNumber", alice.phoneNumber()).put("payload", "no id"));

            assertThat(a.waitFor(type("ERROR", "id", unknownId)).get("payload").asText()).isEqualTo("UNKNOWN_RECIPIENT");
            assertThat(a.waitFor(type("ERROR", "payload", "INVALID_ID"))).isNotNull();
            assertThat(a.isOpen()).isTrue();
        }
    }

    private List<JsonNode> history(TestClient.User self, TestClient.User peer) {
        List<JsonNode> messages = new ArrayList<>();
        client().get("/messages/" + encode(peer.phoneNumber()) + "?size=200", self).body().forEach(messages::add);
        return messages;
    }

    private String statusOf(TestClient.User self, TestClient.User peer, String id) {
        return history(self, peer).stream().filter(m -> m.get("id").asText().equals(id))
                .map(m -> m.get("status").asText()).findFirst().orElse(null);
    }
}
