package org.uj777.websocket;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WebSocketSessionRegistryTest {

    private static final String ALICE = "+910000000001";

    private final WebSocketSessionRegistry registry = new WebSocketSessionRegistry();

    @Test
    void closingTheOldSocketAfterAReconnectKeepsTheNewOneRegistered() {
        WebSocketSession oldSession = openSession();
        WebSocketSession newSession = openSession();
        registry.register(ALICE, oldSession);
        registry.register(ALICE, newSession);

        boolean removedOld = registry.remove(ALICE, oldSession);

        assertThat(removedOld).isFalse();
        assertThat(registry.isOnline(ALICE)).isTrue();
        assertThat(registry.onlinePhoneNumbers()).containsExactly(ALICE);
    }

    @Test
    void closingTheRegisteredSocketUnregistersIt() {
        WebSocketSession session = openSession();
        registry.register(ALICE, session);

        assertThat(registry.remove(ALICE, session)).isTrue();
        assertThat(registry.isOnline(ALICE)).isFalse();
        assertThat(registry.onlinePhoneNumbers()).isEmpty();
    }

    private WebSocketSession openSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
