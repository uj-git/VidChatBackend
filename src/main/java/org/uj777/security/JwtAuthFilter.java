package org.uj777.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // never log the header itself: it is a bearer token, and anyone who can read the logs could replay it
        String header = request.getHeader("Authorization");

        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            if (jwtUtil.isTokenValid(token)) {
                Claims claims = jwtUtil.extractClaims(token);
                String phoneNumber = claims.getSubject();
                var auth = new UsernamePasswordAuthenticationToken(phoneNumber, null, List.of());
                SecurityContextHolder.getContext().setAuthentication(auth);
                log.debug("Authenticated {} {} as {}", request.getMethod(), request.getRequestURI(), phoneNumber);
            } else {
                log.debug("Bearer token on {} {} failed validation", request.getMethod(), request.getRequestURI());
            }
        }
        filterChain.doFilter(request, response);
    }
}