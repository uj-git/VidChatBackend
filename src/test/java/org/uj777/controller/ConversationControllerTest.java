package org.uj777.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.uj777.dto.conversation.ConversationResponse;
import org.uj777.dto.conversation.LastMessageResponse;
import org.uj777.entity.DeliveryStatus;
import org.uj777.security.JwtAuthFilter;
import org.uj777.security.JwtAuthenticationEntryPoint;
import org.uj777.security.JwtUtil;
import org.uj777.security.SecurityConfig;
import org.uj777.service.ConversationService;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Uses the real SecurityConfig + JwtAuthFilter, so these assert the actual auth wiring, not a mocked-out version of it
@WebMvcTest(ConversationController.class)
@Import({SecurityConfig.class, JwtAuthFilter.class, JwtAuthenticationEntryPoint.class, JwtUtil.class})
@TestPropertySource(properties = "jwt.secret=test-only-secret-that-is-at-least-32-chars")
class ConversationControllerTest {

    private static final String ME = "+910000000001";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JwtUtil jwtUtil;
    @MockitoBean
    private ConversationService conversationService;

    @Test
    void returnsCallersConversationsUsingIdentityFromToken() throws Exception {
        when(conversationService.getConversations(ME)).thenReturn(List.of(new ConversationResponse(
                "+910000000002", "Bob B", "bob",
                new LastMessageResponse("m1", "+910000000002", "hey", Instant.ofEpochSecond(100), DeliveryStatus.DELIVERED),
                2
        )));

        mockMvc.perform(get("/conversations").header("Authorization", "Bearer " + jwtUtil.generateToken(1L, ME)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].peerPhoneNumber").value("+910000000002"))
                .andExpect(jsonPath("$[0].peerUsername").value("bob"))
                .andExpect(jsonPath("$[0].peerDisplayName").value("Bob B"))
                .andExpect(jsonPath("$[0].lastMessage.id").value("m1"))
                .andExpect(jsonPath("$[0].lastMessage.payload").value("hey"))
                .andExpect(jsonPath("$[0].lastMessage.senderPhoneNumber").value("+910000000002"))
                .andExpect(jsonPath("$[0].lastMessage.status").value("DELIVERED"))
                .andExpect(jsonPath("$[0].unreadCount").value(2));

        verify(conversationService).getConversations(ME);
    }

    @Test
    void rejectsRequestWithoutToken() throws Exception {
        mockMvc.perform(get("/conversations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Unauthorized"));

        verify(conversationService, never()).getConversations(any());
    }

    @Test
    void rejectsTamperedToken() throws Exception {
        String token = jwtUtil.generateToken(1L, ME);
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("AA") ? "BB" : "AA");

        mockMvc.perform(get("/conversations").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized());

        verify(conversationService, never()).getConversations(any());
    }
}
