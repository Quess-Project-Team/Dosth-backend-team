package com.dosth.backend.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AdminCustomerUpdateRequest(
        @Size(max = 150)
        String fullName,
        @Email(message = "Invalid email format")
        @Size(max = 254)
        String email,
        @Pattern(regexp = "^\\+?[0-9]{10,15}$", message = "Invalid phone number format")
        @Size(max = 20)
        String phone
) {
    public AdminCustomerUpdateRequest {
        fullName = fullName == null ? null : fullName.trim();
        email = email == null ? null : email.trim();
        phone = phone == null ? null : phone.trim();
    }

    public AdminCustomerUpdateRequest(String fullName) {
        this(fullName, null, null);
    }
}
