package org.uj777.websocket;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class WebSocketSessionRegistry {

    private final ConcurrentHashMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    public void register(String phoneNumber, WebSocketSession session) {
        sessions.put(phoneNumber, session);
    }

    // Removes the entry only if it still points at this exact session. When a client reconnects, the new socket
    // registers first and the old socket's close often arrives later; removing by phone number alone would
    // unregister the live socket. Returns whether this session was the registered one.
    public boolean remove(String phoneNumber, WebSocketSession session) {
        return sessions.remove(phoneNumber, session);
    }

    public boolean isOnline(String phoneNumber) {
        WebSocketSession session = sessions.get(phoneNumber);
        return session != null && session.isOpen();
    }

    public List<String> onlinePhoneNumbers() {
        return sessions.entrySet().stream()
                .filter(entry -> entry.getValue().isOpen())
                .map(Map.Entry::getKey)
                .toList();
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
