package org.uj777.websocket;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {
    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String phoneNumber = (String) session.getAttributes().get("phoneNumber");
        print("New connection established: " + session.getId() + " — user: " + phoneNumber);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String phoneNumber = (String) session.getAttributes().get("phoneNumber");
        print("Message from " + phoneNumber + ": " + message.getPayload());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String phoneNumber = (String) session.getAttributes().get("phoneNumber");
        print("Connection closed for: " + phoneNumber);
    }

    private void print(String message) {
        System.out.println(message);
    }
}
