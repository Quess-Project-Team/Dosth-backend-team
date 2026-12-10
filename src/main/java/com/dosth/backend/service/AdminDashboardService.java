package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminDashboardResponse;
import com.dosth.backend.dto.CustomerStatusSummary;
import com.dosth.backend.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminDashboardService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate jdbcTemplate;
    private final UserRepository userRepository;

    public AdminDashboardService(JdbcTemplate jdbcTemplate, UserRepository userRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public AdminDashboardResponse getDashboard(LocalDate fromDate, LocalDate toDate) {
        LocalDate to = toDate != null ? toDate : LocalDate.now(KOLKATA_ZONE);
        LocalDate from = fromDate != null ? fromDate : to.minusDays(30);

        if (from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE", "'from' date must be on or before 'to' date");
        }
        if (ChronoUnit.DAYS.between(from, to) > 366) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE", "Date range must not exceed 366 days");
        }

        OffsetDateTime fromStart = from.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();
        OffsetDateTime toEndExclusive = to.plusDays(1).atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();

        AdminDashboardResponse.CustomerMetrics customers = getCustomerMetrics(fromStart, toEndExclusive);
        AdminDashboardResponse.HelperMetrics helpers = getHelperMetrics(fromStart, toEndExclusive);
        AdminDashboardResponse.KycMetrics kyc = getKycMetrics();
        AdminDashboardResponse.BookingMetrics bookings = getBookingMetrics(fromStart, toEndExclusive);
        AdminDashboardResponse.PaymentMetrics payments = getPaymentMetrics(fromStart, toEndExclusive);
        AdminDashboardResponse.EarningMetrics earnings = getEarningMetrics(fromStart, toEndExclusive);
        AdminDashboardResponse.CatalogMetrics catalog = getCatalogMetrics();

        return new AdminDashboardResponse(
                customers,
                helpers,
                kyc,
                bookings,
                payments,
                earnings,
                catalog,
                OffsetDateTime.now(ZoneOffset.UTC),
                new AdminDashboardResponse.DateRange(from, to)
        );
    }

    private AdminDashboardResponse.CustomerMetrics getCustomerMetrics(OffsetDateTime fromStart, OffsetDateTime toEndExclusive) {
        CustomerStatusSummary summary = userRepository.countCustomerSummary();
        long total = summary.getTotalCustomers() != null ? summary.getTotalCustomers() : 0L;
        long active = summary.getActiveCustomers() != null ? summary.getActiveCustomers() : 0L;
        long blocked = summary.getBlockedCustomers() != null ? summary.getBlockedCustomers() : 0L;

        Long newInRange = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM users WHERE role = 'CUSTOMER' AND created_at >= ? AND created_at < ?",
                Long.class,
                fromStart,
                toEndExclusive
        );

        return new AdminDashboardResponse.CustomerMetrics(
                total,
                active,
                blocked,
                newInRange != null ? newInRange : 0L
        );
    }

    private AdminDashboardResponse.HelperMetrics getHelperMetrics(OffsetDateTime fromStart, OffsetDateTime toEndExclusive) {
        // The profile PK makes this a one-to-one join. Do not join KYC documents,
        // categories, or presence: approval, account activation and availability differ.
        return jdbcTemplate.queryForObject("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE u.status = 'ACTIVE') AS active_accounts,
                       count(*) FILTER (WHERE u.created_at >= ? AND u.created_at < ?) AS new_in_range,
                       count(*) FILTER (WHERE u.status = 'ACTIVE' AND hp.approval_status = 'APPROVED') AS active_approved,
                       count(*) FILTER (WHERE u.status = 'ACTIVE' AND hp.approval_status = 'PENDING_APPROVAL') AS active_pending,
                       count(*) FILTER (WHERE u.status = 'SUSPENDED') AS suspended_accounts,
                       count(*) FILTER (WHERE u.status = 'DEACTIVATED') AS deactivated_accounts,
                       count(*) FILTER (WHERE hp.approval_status = 'PENDING_APPROVAL') AS pending_profiles,
                       count(*) FILTER (WHERE hp.approval_status = 'APPROVED') AS approved_profiles,
                       count(*) FILTER (WHERE hp.approval_status = 'REJECTED') AS rejected_profiles,
                       count(*) FILTER (WHERE hp.approval_status = 'SUSPENDED') AS suspended_profiles
                FROM users u
                LEFT JOIN helper_profiles hp ON hp.user_id = u.id
                WHERE u.role = 'HELPER'
                """, (rs, rowNum) -> {
                    Map<String, Long> statusMap = new LinkedHashMap<>();
                    statusMap.put("PENDING_APPROVAL", rs.getLong("pending_profiles"));
                    statusMap.put("APPROVED", rs.getLong("approved_profiles"));
                    statusMap.put("REJECTED", rs.getLong("rejected_profiles"));
                    statusMap.put("SUSPENDED", rs.getLong("suspended_profiles"));
                    return new AdminDashboardResponse.HelperMetrics(
                            rs.getLong("total"), statusMap, rs.getLong("active_accounts"),
                            rs.getLong("new_in_range"), rs.getLong("active_approved"),
                            rs.getLong("active_pending"), rs.getLong("suspended_accounts"),
                            rs.getLong("deactivated_accounts"));
                }, fromStart, toEndExclusive);
    }

    private AdminDashboardResponse.KycMetrics getKycMetrics() {
        Map<String, Long> kycMap = new LinkedHashMap<>();
        for (String s : List.of("DRAFT", "SUBMITTED", "IN_REVIEW", "APPROVED", "REJECTED")) {
            kycMap.put(s, 0L);
        }

        jdbcTemplate.query("SELECT status, count(*) as cnt FROM helper_kyc_applications GROUP BY status", rs -> {
            String status = rs.getString("status");
            if (status != null && kycMap.containsKey(status)) {
                kycMap.put(status, rs.getLong("cnt"));
            }
        });

        Double newestPendingAge = jdbcTemplate.queryForObject("""
            SELECT EXTRACT(EPOCH FROM (NOW() - MAX(submitted_at))) / 3600.0
            FROM helper_kyc_applications
            WHERE status = 'SUBMITTED'
            """, Double.class);

        Long ageHours = newestPendingAge != null ? Math.round(newestPendingAge) : null;

        return new AdminDashboardResponse.KycMetrics(
                kycMap.get("SUBMITTED"),
                kycMap.get("IN_REVIEW"),
                kycMap.get("APPROVED"),
                kycMap.get("REJECTED"),
                kycMap.get("DRAFT"),
                ageHours
        );
    }

    private AdminDashboardResponse.BookingMetrics getBookingMetrics(OffsetDateTime fromStart, OffsetDateTime toEndExclusive) {
        Long totalBookings = jdbcTemplate.queryForObject("SELECT count(*) FROM bookings", Long.class);

        Map<String, Long> statusMap = new LinkedHashMap<>();
        for (String s : List.of("SEARCHING", "ASSIGNED", "EN_ROUTE", "STARTED", "COMPLETED", "PAID", "CANCELLED", "NO_HELPER", "DISPUTED")) {
            statusMap.put(s, 0L);
        }

        jdbcTemplate.query("SELECT status::text as status, count(*) as cnt FROM bookings GROUP BY status", rs -> {
            String status = rs.getString("status");
            if (status != null && statusMap.containsKey(status)) {
                statusMap.put(status, rs.getLong("cnt"));
            }
        });

        Long createdInRange = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bookings WHERE created_at >= ? AND created_at < ?",
                Long.class,
                fromStart,
                toEndExclusive
        );

        Long completedInRange = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bookings WHERE status IN ('COMPLETED', 'PAID') AND updated_at >= ? AND updated_at < ?",
                Long.class,
                fromStart,
                toEndExclusive
        );

        return new AdminDashboardResponse.BookingMetrics(
                totalBookings != null ? totalBookings : 0L,
                statusMap,
                createdInRange != null ? createdInRange : 0L,
                completedInRange != null ? completedInRange : 0L
        );
    }

    private AdminDashboardResponse.PaymentMetrics getPaymentMetrics(OffsetDateTime fromStart, OffsetDateTime toEndExclusive) {
        Map<String, Long> statusMap = new LinkedHashMap<>();
        for (String s : List.of("CREATED", "PENDING", "SUCCESS", "FAILED", "REFUNDED")) {
            statusMap.put(s, 0L);
        }

        jdbcTemplate.query("SELECT status::text as status, count(*) as cnt FROM payments GROUP BY status", rs -> {
            String status = rs.getString("status");
            if (status != null && statusMap.containsKey(status)) {
                statusMap.put(status, rs.getLong("cnt"));
            }
        });

        Long paidInRangeCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payments WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?",
                Long.class,
                fromStart,
                toEndExclusive
        );

        BigDecimal gross = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM payments WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?",
                BigDecimal.class,
                fromStart,
                toEndExclusive
        );

        Long failedInRange = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payments WHERE status = 'FAILED' AND created_at >= ? AND created_at < ?",
                Long.class,
                fromStart,
                toEndExclusive
        );

        return new AdminDashboardResponse.PaymentMetrics(
                statusMap,
                paidInRangeCount != null ? paidInRangeCount : 0L,
                (gross != null ? gross : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
                failedInRange != null ? failedInRange : 0L
        );
    }

    private AdminDashboardResponse.EarningMetrics getEarningMetrics(OffsetDateTime fromStart, OffsetDateTime toEndExclusive) {
        BigDecimal commission = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries WHERE entry_type = 'PLATFORM_COMMISSION' AND created_at >= ? AND created_at < ?",
                BigDecimal.class,
                fromStart,
                toEndExclusive
        );

        BigDecimal fees = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(COALESCE(fee_amount, 0) + COALESCE(fee_tax_amount, 0)), 0) FROM payments WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?",
                BigDecimal.class,
                fromStart,
                toEndExclusive
        );

        BigDecimal helperEarned = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries WHERE entry_type = 'HELPER_EARNING' AND created_at >= ? AND created_at < ?",
                BigDecimal.class,
                fromStart,
                toEndExclusive
        );

        return new AdminDashboardResponse.EarningMetrics(
                (commission != null ? commission : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
                (fees != null ? fees : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
                (helperEarned != null ? helperEarned : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
        );
    }

    private AdminDashboardResponse.CatalogMetrics getCatalogMetrics() {
        Long active = jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE active = true", Long.class);
        Long inactive = jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE active = false", Long.class);

        Long withoutCurrentRate = jdbcTemplate.queryForObject("""
            SELECT count(*) FROM categories c
            WHERE NOT EXISTS (
                SELECT 1 FROM category_rates cr
                WHERE cr.category_id = c.id
                  AND cr.effective_from <= NOW()
                  AND (cr.effective_to IS NULL OR cr.effective_to > NOW())
            )
            """, Long.class);

        return new AdminDashboardResponse.CatalogMetrics(
                active != null ? active : 0L,
                inactive != null ? inactive : 0L,
                withoutCurrentRate != null ? withoutCurrentRate : 0L
        );
    }
}
