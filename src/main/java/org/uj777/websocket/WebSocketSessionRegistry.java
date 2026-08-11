package org.uj777.websocket;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class WebSocketSessionRegistry {

    private final ConcurrentHashMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    public void register(String phoneNumber, WebSocketSession session) {
        sessions.put(phoneNumber, session);
    }

    public void remove(String phoneNumber) {
        sessions.remove(phoneNumber);
    }

    public boolean isOnline(String phoneNumber) {
        WebSocketSession session = sessions.get(phoneNumber);
        return session != null && session.isOpen();
    }

    public boolean sendTo(String phoneNumber, TextMessage message) throws IOException {
        WebSocketSession session = sessions.get(phoneNumber);
        if (session == null || !session.isOpen()) {
            return false;
        }
        // Tomcat's WebSocketSession.sendMessage isn't thread-safe against concurrent callers targeting the same session
        synchronized (session) {
            session.sendMessage(message);
        }
        return true;
    }
}
