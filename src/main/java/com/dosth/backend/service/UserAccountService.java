package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UserAccountService {

    private final UserAuthRepository userAuthRepository;

    public UserAccountService(UserAuthRepository userAuthRepository) {
        this.userAuthRepository = userAuthRepository;
    }

    public UserSummaryResponse me(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "User ID is required");
        }

        LoginAccount account = userAuthRepository.findAccountSummary(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Account not found"));

        if (!("CUSTOMER".equalsIgnoreCase(account.role()) || "HELPER".equalsIgnoreCase(account.role()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied");
        }

        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ACTIVE", "Account is not active");
        }

        return new UserSummaryResponse(
                account.userId(),
                account.username(),
                account.role(),
                account.name(),
                account.phone(),
                "CUSTOMER".equalsIgnoreCase(account.role()) ? account.email() : null,
                "HELPER".equalsIgnoreCase(account.role()) ? account.approvalStatus() : null
        );
    }
}
