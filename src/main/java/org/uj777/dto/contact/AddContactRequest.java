package org.uj777.dto.contact;

import jakarta.validation.constraints.NotBlank;

public record AddContactRequest(
        @NotBlank(message = "Identifier is required")
        String identifier // can be username, phone number, or email
) {}