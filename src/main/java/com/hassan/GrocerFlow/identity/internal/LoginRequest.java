package com.hassan.GrocerFlow.identity.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
    @NotBlank(message = "identifier is required")
    @Size(max = 255, message = "identifier must be at most 255 characters")
    String identifier,

    @NotBlank(message = "password is required")
    @Size(max = 72, message = "password must be at most 72 characters")
    String password
) {
}
