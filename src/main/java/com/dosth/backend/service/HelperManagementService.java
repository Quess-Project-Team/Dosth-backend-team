package com.dosth.backend.service;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperProfilePatchRequest;
import com.dosth.backend.repository.HelperManagementRepository;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class HelperManagementService {

    private final HelperManagementRepository managementRepository;
    private final HelperDirectoryService directoryService;
    private final UserRepository userRepository;

    public HelperManagementService(HelperManagementRepository managementRepository,
            HelperDirectoryService directoryService, UserRepository userRepository) {
        this.managementRepository = managementRepository;
        this.directoryService = directoryService;
        this.userRepository = userRepository;
    }

    @Transactional
    public HelperDirectoryItemResponse updateProfile(Long helperId,
            HelperProfilePatchRequest request, String adminSubject) {
        Long adminId = requireActiveAdmin(adminSubject);
        HelperManagementRepository.LockedHelper current = managementRepository.lockHelper(helperId)
                .orElseThrow(this::helperNotFound);

        String name = request.fullNamePresent() ? request.fullName() : current.fullName();
        String photo = request.photoObjectKeyPresent()
                ? request.photoObjectKey() : current.photoObjectKey();
        managementRepository.updateProfile(helperId, name, photo,
                OffsetDateTime.now(ZoneOffset.UTC));
        managementRepository.recordAudit(adminId, "HELPER_PROFILE_UPDATED", helperId);
        return directoryService.getHelper(helperId);
    }

    @Transactional
    public void deactivateHelper(Long helperId, String adminSubject) {
        Long adminId = requireActiveAdmin(adminSubject);
        HelperManagementRepository.LockedHelper current = managementRepository.lockHelper(helperId)
                .orElseThrow(this::helperNotFound);
        if (managementRepository.hasActiveBooking(helperId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Helper has an active booking");
        }
        if ("DEACTIVATED".equals(current.accountStatus())) {
            return;
        }
        managementRepository.deactivateAccount(helperId, OffsetDateTime.now(ZoneOffset.UTC));
        managementRepository.recordAudit(adminId, "HELPER_DEACTIVATED", helperId);
    }

    /** Recheck the database account before exposing or changing protected Helper data. */
    @Transactional(readOnly = true)
    public Long requireActiveAdmin(String subject) {
        final long adminId;
        try {
            adminId = Long.parseLong(subject);
        } catch (NumberFormatException | NullPointerException exception) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin account is unavailable");
        }
        if (adminId <= 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin account is unavailable");
        }
        User admin = userRepository.findById(adminId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Admin account is unavailable"));
        if (admin.getRole() != UserRole.ADMIN || admin.getStatus() != UserStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Admin account is unavailable");
        }
        return adminId;
    }

    private ResponseStatusException helperNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Helper not found");
    }
}
