package com.flyck.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
        @NotBlank
        @Size(max = 256)
        String token,
        @NotBlank
        @Size(min = 8, max = 128, message = "Password must be at least 8 characters")
        String newPassword
        ) {}
