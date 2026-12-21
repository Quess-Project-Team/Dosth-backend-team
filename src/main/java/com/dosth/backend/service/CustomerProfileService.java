package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileUpdateRequest;
import com.dosth.backend.entity.CustomerProfile;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.AdminCustomerAuditRepository;
import com.dosth.backend.repository.CustomerProfileRepository;
import com.dosth.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerProfileService {

    private final UserRepository userRepository;
    private final CustomerProfileRepository profileRepository;
    private final AdminCustomerAuditRepository auditRepository;

    public CustomerProfileService(
            UserRepository userRepository,
            CustomerProfileRepository profileRepository,
            AdminCustomerAuditRepository auditRepository
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.auditRepository = auditRepository;
    }

    @Transactional(readOnly = true)
    public CustomerProfileResponse getProfile(Long customerId) {
        User user = findActiveCustomer(customerId);
        CustomerProfile profile = profileRepository.findById(customerId).orElse(null);

        return new CustomerProfileResponse(
                user.getId(),
                profile != null ? profile.getFullName() : null,
                user.getPhone(),
                profile != null ? profile.getEmail() : null,
                user.getCreatedAt(),
                profile != null && profile.hasProfilePicture(),
                profile != null ? profile.getProfilePictureVersion() : null
        );
    }

    @Transactional
    public CustomerProfileResponse updateProfile(Long customerId, CustomerProfileUpdateRequest request) {
        String normalizedFullName = AuthInputNormalizer.normalizeName(request != null ? request.fullName() : null, "fullName");
        User user = findActiveCustomer(customerId);
        CustomerProfile profile = profileRepository.findById(customerId).orElse(null);

        if (profile == null) {
            profile = new CustomerProfile(customerId, normalizedFullName);
        } else {
            profile.changeFullName(normalizedFullName);
        }

        profileRepository.save(profile);
        user.markUpdated();
        auditRepository.recordProfileUpdate(customerId, customerId);

        return new CustomerProfileResponse(
                user.getId(),
                profile.getFullName(),
                user.getPhone(),
                profile.getEmail(),
                user.getCreatedAt(),
                profile.hasProfilePicture(),
                profile.getProfilePictureVersion()
        );
    }

    private User findActiveCustomer(Long customerId) {
        if (customerId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }

        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found"));

        if (user.getRole() != UserRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers may access this profile");
        }

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Customer account is not active");
        }

        return user;
    }
}
