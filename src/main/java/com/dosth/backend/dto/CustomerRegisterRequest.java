package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CustomerRegisterRequest(
    @NotBlank
    @Pattern(
        regexp = "^[A-Za-z][A-Za-z0-9_.]{3,29}$",
        message = "Username must be 4-30 characters, start with a letter and contain only letters, digits, underscore or dot"
    )
    String username,

    @NotBlank
    @Size(max = 150)
    String name,

    @NotBlank
    @Size(max = 20)
    String phone,

    @NotBlank
    @Size(max = 254)
    String email,

    @NotBlank
    @Size(min = 8, max = 72)
    @Pattern(
        regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9\\s])\\S{8,72}$",
        message = "Password must be 8-72 characters with at least one uppercase letter, one lowercase letter, one digit and one special character, and no spaces"
    )
    String password
) {}
