package org.uj777.dto.user;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank(message = "Phone number or username is required")
        String identifier,

        @NotBlank(message = "Password is required")
        String password
) {}
