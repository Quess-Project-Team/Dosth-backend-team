package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Shared category validation and booking eligibility rules for customer, helper,
 * and admin dispute workflows.
 */
public final class DisputeRules {

    public static final String CATEGORY_REGEX =
            "GENERAL|SAFETY|BEHAVIOR|SERVICE_QUALITY|BILLING_OVERTIME|DAMAGE|OTHER";

    public static final String INVALID_CATEGORY_MESSAGE =
            "Category must be one of GENERAL, SAFETY, BEHAVIOR, SERVICE_QUALITY, BILLING_OVERTIME, DAMAGE, OTHER";

    public static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "GENERAL",
            "SAFETY",
            "BEHAVIOR",
            "SERVICE_QUALITY",
            "BILLING_OVERTIME",
            "DAMAGE",
            "OTHER"
    );

    public static final Set<String> ELIGIBLE_BOOKING_STATUSES = Set.of(
            "STARTED",
            "COMPLETED",
            "PAID",
            "DISPUTED",
            "CANCELLED"
    );

    private DisputeRules() {
    }

    public static boolean isBookingStatusEligible(String bookingStatus) {
        return bookingStatus != null && ELIGIBLE_BOOKING_STATUSES.contains(bookingStatus);
    }

    /** Validates and defaults dispute category on creation (null -> GENERAL). */
    public static String normalizeCreateCategory(String rawCategory) {
        if (rawCategory == null) {
            return "GENERAL";
        }
        String candidate = rawCategory.trim().toUpperCase(Locale.ROOT);
        if (rawCategory.isBlank() || !ALLOWED_CATEGORIES.contains(candidate)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    List.of(new ApiFieldError("category", INVALID_CATEGORY_MESSAGE))
            );
        }
        return candidate;
    }

    /** Validates optional category query filter for admin listing. */
    public static String normalizeFilterCategory(String rawCategory) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return null;
        }
        String candidate = rawCategory.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_CATEGORIES.contains(candidate)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_PARAMETER",
                    "Invalid dispute category: " + rawCategory
            );
        }
        return candidate;
    }
}
