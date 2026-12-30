package com.flyck.auth.dto;

import com.flyck.auth.entity.User.Role;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank
        @Size(min = 2, max = 100)
        String name,
        @NotBlank
        @Email
        @Size(max = 160)
        String email,
        @NotBlank
        @Pattern(regexp = "^[0-9+\\-\\s]{7,20}$", message = "Invalid phone number format")
        String phone,
        @NotBlank
        @Size(min = 8, max = 128, message = "Password must be at least 8 characters")
        String password,
        @NotNull
        Role role,
        Long assignedStoreId,
        String vehicleNumber
        ) {}
