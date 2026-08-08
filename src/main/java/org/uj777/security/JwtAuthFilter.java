package org.uj777.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        System.out.println("JwtAuthFilter — raw Authorization header: [" + header + "]");

        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            if (jwtUtil.isTokenValid(token)) {
                Claims claims = jwtUtil.extractClaims(token);
                String phoneNumber = claims.getSubject();
                var auth = new UsernamePasswordAuthenticationToken(phoneNumber, null, List.of());
                SecurityContextHolder.getContext().setAuthentication(auth);
                System.out.println("JwtAuthFilter — authentication set for: " + phoneNumber);
            } else {
                System.out.println("JwtAuthFilter — token present but failed validation");
            }
        } else {
            System.out.println("JwtAuthFilter — no valid Bearer header found, skipping auth");
        }
        filterChain.doFilter(request, response);
    }
}