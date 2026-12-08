package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminCustomerPageResponse;
import com.dosth.backend.dto.AdminCustomerResponse;
import com.dosth.backend.dto.AdminCustomerStatus;
import com.dosth.backend.dto.AdminCustomerSummaryResponse;
import com.dosth.backend.dto.AdminCustomerUpdateRequest;
import com.dosth.backend.dto.CustomerStatusSummary;
import com.dosth.backend.repository.AdminCustomerAuditRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.entity.CustomerProfile;
import com.dosth.backend.repository.CustomerProfileRepository;
import com.dosth.backend.dto.CustomerSummaryProjection;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

@Service
public class AdminCustomerService {

    private static final String DEFAULT_SORT_BY = "createdAt";
    private static final String DEFAULT_SORT_DIRECTION = "DESC";

    private final UserRepository userRepository;
    private final CustomerProfileRepository customerProfileRepository;
    private final AdminCustomerAuditRepository auditRepository;

    public AdminCustomerService(
            UserRepository userRepository,
            CustomerProfileRepository customerProfileRepository,
            AdminCustomerAuditRepository auditRepository
    ) {
        this.userRepository = userRepository;
        this.customerProfileRepository = customerProfileRepository;
        this.auditRepository = auditRepository;
    }

    @Transactional(readOnly = true)
    public AdminCustomerPageResponse listCustomers(
            int page,
            int size,
            String search,
            String status,
            LocalDate registeredFrom,
            LocalDate registeredTo,
            String sortBy,
            String direction
    ) {
        if (registeredFrom != null && registeredTo != null && registeredFrom.isAfter(registeredTo)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "registeredFrom must be on or before registeredTo"
            );
        }

        String normalizedSortBy = normalizeSortBy(sortBy);
        String normalizedDirection = normalizeDirection(direction);
        String normalizedStatus = normalizeStatus(status);
        OffsetDateTime from = registeredFrom == null
                ? null
                : registeredFrom.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime toExclusive = registeredTo == null
                ? null
                : registeredTo.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        String normalizedSearch = search == null || search.isBlank() ? null : search.trim();

        Page<CustomerSummaryProjection> customers = userRepository.searchCustomers(
                normalizedStatus,
                normalizedSearch,
                from,
                toExclusive,
                normalizedSortBy,
                normalizedDirection,
                PageRequest.of(page, size)
        );

        Page<AdminCustomerResponse> responsePage = customers.map(this::toResponse);
        return new AdminCustomerPageResponse(
                responsePage.getContent(),
                responsePage.getNumber(),
                responsePage.getSize(),
                responsePage.getTotalElements(),
                responsePage.getTotalPages(),
                responsePage.isFirst(),
                responsePage.isLast()
        );
    }

    @Transactional(readOnly = true)
    public AdminCustomerSummaryResponse getCustomerSummary() {
        CustomerStatusSummary summary = userRepository.countCustomerSummary();
        return new AdminCustomerSummaryResponse(
                toLong(summary.getTotalCustomers()),
                toLong(summary.getActiveCustomers()),
                toLong(summary.getBlockedCustomers())
        );
    }

    @Transactional(readOnly = true)
    public AdminCustomerResponse getCustomer(Long customerId) {
        User customer = findCustomer(customerId);
        return toResponse(customer);
    }

    @Transactional
    public AdminCustomerResponse updateCustomer(
            Long adminId,
            Long customerId,
            AdminCustomerUpdateRequest request
    ) {
        if (request == null || (request.fullName() == null && request.email() == null && request.phone() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one field must be provided");
        }

        String normalizedFullName = null;
        if (request.fullName() != null) {
            normalizedFullName = request.fullName().trim();
            if (normalizedFullName.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Full name must not be blank");
            }
        }

        String normalizedEmail = null;
        if (request.email() != null) {
            normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
            if (normalizedEmail.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email must not be blank");
            }
        }

        String normalizedPhone = null;
        if (request.phone() != null) {
            if (request.phone().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone number must not be blank");
            }
            normalizedPhone = AuthInputNormalizer.normalizePhone(request.phone());
        }

        User customer = findCustomer(customerId);
        CustomerProfile profile = customerProfileRepository.findById(customerId).orElse(null);
        boolean profileIsNew = profile == null;
        if (profileIsNew) {
            profile = new CustomerProfile(customerId, normalizedFullName);
        }

        boolean changed = profileIsNew;

        if (normalizedFullName != null && !Objects.equals(profile.getFullName(), normalizedFullName)) {
            profile.changeFullName(normalizedFullName);
            changed = true;
        }

        if (normalizedEmail != null && !Objects.equals(profile.getEmail(), normalizedEmail)) {
            if (customerProfileRepository.existsByEmailIgnoreCaseAndUserIdNot(normalizedEmail, customerId)) {
                throw new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email address is already registered");
            }
            profile.changeEmail(normalizedEmail);
            changed = true;
        }

        boolean phoneChanged = false;
        if (normalizedPhone != null && !Objects.equals(customer.getPhone(), normalizedPhone)) {
            if (userRepository.existsByPhoneAndIdNot(normalizedPhone, customerId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Phone number already exists");
            }
            customer.changePhone(normalizedPhone);
            phoneChanged = true;
            changed = true;
        }

        if (changed) {
            try {
                customerProfileRepository.save(profile);
                customerProfileRepository.flush();
                if (phoneChanged) {
                    userRepository.save(customer);
                    userRepository.flush();
                } else {
                    customer.markUpdated();
                }
            } catch (DataIntegrityViolationException ex) {
                ApiException apiException = RegistrationConflictMapper.toApiException(ex);
                if (apiException != null) {
                    throw apiException;
                }
                throw ex;
            }
            auditRepository.recordProfileUpdate(adminId, customerId);
        }

        return toResponse(customer, profile);
    }

    @Transactional
    public AdminCustomerResponse updateCustomerStatus(
            Long adminId,
            Long customerId,
            UserStatus status
    ) {
        User customer = findCustomer(customerId);
        UserStatus previousStatus = customer.getStatus();

        if (previousStatus != status) {
            customer.changeStatus(status);
            userRepository.save(customer);
            auditRepository.recordStatusChange(adminId, customerId, previousStatus, status);
        }

        return toResponse(customer);
    }

    @Transactional
    public AdminCustomerResponse blockCustomer(Long adminId, Long customerId) {
        return updateCustomerStatus(adminId, customerId, UserStatus.SUSPENDED);
    }

    @Transactional
    public AdminCustomerResponse unblockCustomer(Long adminId, Long customerId) {
        return updateCustomerStatus(adminId, customerId, UserStatus.ACTIVE);
    }

    private User findCustomer(Long customerId) {
        User user = userRepository.findById(customerId)
                .filter(candidate -> candidate.getRole() == UserRole.CUSTOMER)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Customer not found"
                ));
        return user;
    }

    private AdminCustomerResponse toResponse(User user) {
        CustomerProfile profile = customerProfileRepository.findById(user.getId()).orElse(null);
        return toResponse(user, profile);
    }

    private AdminCustomerResponse toResponse(CustomerSummaryProjection customer) {
        return new AdminCustomerResponse(
                customer.getId(),
                customer.getFullName(),
                customer.getPhone(),
                customer.getEmail(),
                toCustomerStatus(UserStatus.valueOf(customer.getStatus())),
                customer.getRegisteredAt().atOffset(ZoneOffset.UTC)
        );
    }

    private AdminCustomerResponse toResponse(User user, CustomerProfile profile) {
        return new AdminCustomerResponse(
                user.getId(),
                profile == null ? null : profile.getFullName(),
                user.getPhone(),
                profile == null ? null : profile.getEmail(),
                toCustomerStatus(user.getStatus()),
                user.getCreatedAt()
        );
    }

    private AdminCustomerStatus toCustomerStatus(UserStatus status) {
        return status == UserStatus.ACTIVE
                ? AdminCustomerStatus.ACTIVE
                : AdminCustomerStatus.BLOCKED;
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }

        String candidate = status.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (candidate) {
            case "ALL" -> null;
            case "ACTIVE", "BLOCKED", "SUSPENDED", "DEACTIVATED" -> candidate;
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "status must be ACTIVE, BLOCKED, SUSPENDED, DEACTIVATED, or ALL"
            );
        };
    }

    private static long toLong(Number value) {
        return value == null ? 0L : value.longValue();
    }

    private String normalizeSortBy(String sortBy) {
        String candidate = sortBy == null || sortBy.isBlank() ? DEFAULT_SORT_BY : sortBy;
        return switch (candidate) {
            case "createdAt", "fullName", "phone", "status" -> candidate;
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported sortBy value"
            );
        };
    }

    private String normalizeDirection(String direction) {
        String candidate = direction == null || direction.isBlank()
                ? DEFAULT_SORT_DIRECTION
                : direction.toUpperCase(java.util.Locale.ROOT);
        return switch (candidate) {
            case "ASC", "DESC" -> candidate;
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "direction must be ASC or DESC"
            );
        };
    }
}
