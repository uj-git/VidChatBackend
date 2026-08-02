package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.uj777.dto.user.AuthResponse;
import org.uj777.dto.user.LoginRequest;
import org.uj777.dto.user.RegisterUserRequest;
import org.uj777.entity.User;
import org.uj777.repository.UserRepository;
import org.uj777.security.JwtUtil;
import org.uj777.service.AuthService;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    @Override
    public AuthResponse login(LoginRequest loginRequest) {
        User user = userRepository.findByPhoneNumber(loginRequest.identifier())
                .or(() -> userRepository.findByUsername(loginRequest.identifier()))
                .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));

        if (!passwordEncoder.matches(loginRequest.password(), user.getPassword())) {
            throw new BadCredentialsException("Invalid credentials");
        }

        String jwtAuthToken = jwtUtil.generateToken(user.getId(), user.getPhoneNumber());
        boolean profileComplete = user.getEmail() != null && user.getDisplayName() != null;

        return new AuthResponse(jwtAuthToken, user.getId(), user.getPhoneNumber(), profileComplete);
    }

    @Override
    public AuthResponse register(RegisterUserRequest registerUserRequest) {
        if (userRepository.existsByPhoneNumber(registerUserRequest.phoneNumber())) {
            throw new IllegalArgumentException("Phone number already registered");
        }
        if (userRepository.existsByUsername(registerUserRequest.username())) {
            throw new IllegalArgumentException("Username already taken");
        }

        User user = User.builder()
                .phoneNumber(registerUserRequest.phoneNumber())
                .username(registerUserRequest.username())
                .password(passwordEncoder.encode(registerUserRequest.password()))
                .build();

        User saved = userRepository.save(user);
        String jwtAuthToken = jwtUtil.generateToken(saved.getId(), saved.getPhoneNumber());
        return new AuthResponse(jwtAuthToken, saved.getId(), saved.getPhoneNumber(), false);
    }
}
