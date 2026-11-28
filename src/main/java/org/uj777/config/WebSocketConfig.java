package org.uj777.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import org.uj777.websocket.ChatWebSocketHandler;
import org.uj777.websocket.JwtHandshakeInterceptor;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler chatWebSocketHandler;
    private final JwtHandshakeInterceptor jwtHandshakeInterceptor;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(chatWebSocketHandler, "/ws/chat")
                .addInterceptors(jwtHandshakeInterceptor)
                .setAllowedOrigins("*");

    }

    // Tomcat's default text buffer is 8 KB, and a frame larger than the buffer closes the socket (1009) with no
    // chance to answer -- which also kills a call whose SDP offer is a little over 8 KB. The buffer is set well
    // above websocket.max-payload-length so an oversized payload is still parsed and answered with an ERROR frame;
    // only frames above the buffer itself are closed at the transport level. Tomcat allocates this per session.
    @Bean
    public ServletServerContainerFactoryBean webSocketContainer(
            @Value("${websocket.max-text-message-buffer-size:262144}") int maxTextMessageBufferSize) {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(maxTextMessageBufferSize);
        return container;
    }
}
