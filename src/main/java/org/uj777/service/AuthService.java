package org.uj777.service;

import org.uj777.dto.user.AuthResponse;
import org.uj777.dto.user.LoginRequest;
import org.uj777.dto.user.RegisterUserRequest;

public interface AuthService {
    AuthResponse login(LoginRequest loginRequest);
    AuthResponse register(RegisterUserRequest registerUserRequest);
}
