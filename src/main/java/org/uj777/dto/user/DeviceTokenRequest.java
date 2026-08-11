package org.uj777.dto.user;

import jakarta.validation.constraints.NotBlank;

public record DeviceTokenRequest(
        @NotBlank(message = "Device token is required")
        String deviceToken
) {}
