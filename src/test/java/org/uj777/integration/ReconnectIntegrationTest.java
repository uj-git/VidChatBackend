package org.uj777.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.uj777.integration.TestClient.type;

class ReconnectIntegrationTest extends IntegrationTestBase {

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void closingTheOldSocketAfterReconnectingKeepsTheNewOneLiveAndOnline() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        try (TestClient.Socket b = client().connect(bob)) {
            TestClient.Socket oldSocket = client().connect(alice);
            try (TestClient.Socket newSocket = client().connect(alice)) {
                TestClient.sleep(200);
                oldSocket.close(); // its close arrives after the new socket registered, as on a mobile reconnect

                String id = b.chat(alice, "after the old socket closed");

                assertThat(newSocket.waitFor(type("CHAT", "id", id))).isNotNull();
                assertThat(b.waitFor(type("DELIVERED", "id", id))).isNotNull();
                assertThat(redis.hasKey("presence:online:" + alice.phoneNumber())).isTrue();
                Long ttl = redis.getExpire("presence:online:" + alice.phoneNumber());
                assertThat(ttl).isPositive();
            }
            TestClient.sleep(200);
            assertThat(redis.hasKey("presence:online:" + alice.phoneNumber())).isFalse();
        }
    }
}
