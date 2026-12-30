package com.flyck.auth.dto;

import com.flyck.auth.entity.User.Role;

public record AuthResponse(
        String token,
        Long userId,
        String name,
        Role role,
        Long assignedStoreId
        ) {}
