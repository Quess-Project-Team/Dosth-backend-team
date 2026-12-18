package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminReportResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminReportService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private static final Set<String> ALLOWED_TYPES = Set.of(
            "REVENUE_SUMMARY", "BOOKINGS_SUMMARY", "CATEGORY_PERFORMANCE", "HELPER_PERFORMANCE", "PAYMENT_RECONCILIATION"
    );

    private static final Set<String> ALLOWED_GROUP_BY = Set.of("day", "week", "month");

    private static final int MAX_CSV_ROWS = 50000;

    private final JdbcTemplate jdbcTemplate;

    public AdminReportService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public AdminReportResponse generateJsonReport(
            String reportType,
            LocalDate from,
            LocalDate to,
            String groupBy,
            Integer page,
            Integer size,
            Long categoryId,
            Long helperId
    ) {
        ValidatedParams params = validateAndResolveParams(reportType, from, to, groupBy);

        Object data = switch (params.type) {
            case "REVENUE_SUMMARY" -> generateRevenueSummaryData(params);
            case "BOOKINGS_SUMMARY" -> generateBookingsSummaryData(params);
            case "CATEGORY_PERFORMANCE" -> generateCategoryPerformanceData(params, categoryId);
            case "HELPER_PERFORMANCE" -> generateHelperPerformanceData(params, page != null ? page : 0, size != null ? size : 20, helperId);
            case "PAYMENT_RECONCILIATION" -> generatePaymentReconciliationData(params, page != null ? page : 0, size != null ? size : 20);
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_TYPE_UNKNOWN", "Unknown report type: " + reportType);
        };

        Map<String, String> definitions = getDefinitionsForType(params.type);

        return new AdminReportResponse(
                params.type,
                OffsetDateTime.now(ZoneOffset.UTC),
                new AdminReportResponse.DateRange(params.fromDate, params.toDate),
                params.groupBy,
                data,
                definitions
        );
    }

    @Transactional(readOnly = true)
    public String generateCsvReport(
            String reportType,
            LocalDate from,
            LocalDate to,
            String groupBy,
            Long categoryId,
            Long helperId
    ) {
        ValidatedParams params = validateAndResolveParams(reportType, from, to, groupBy);

        StringBuilder csv = new StringBuilder();

        switch (params.type) {
            case "REVENUE_SUMMARY" -> {
                csv.append("period,paymentsSucceeded,grossCollected,platformCommission,gatewayFees,helperEarnings,averageBookingValue,refundedCount,refundedAmount\r\n");
                Map<String, Object> data = generateRevenueSummaryData(params);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> periods = (List<Map<String, Object>>) data.get("periods");
                checkCsvSize(periods.size());
                for (Map<String, Object> row : periods) {
                    csv.append(escapeCsvCell(String.valueOf(row.get("period")))).append(",")
                       .append(row.get("paymentsSucceeded")).append(",")
                       .append(row.get("grossCollected")).append(",")
                       .append(row.get("platformCommission")).append(",")
                       .append(row.get("gatewayFees")).append(",")
                       .append(row.get("helperEarnings")).append(",")
                       .append(row.get("averageBookingValue")).append(",")
                       .append(row.get("refundedCount")).append(",")
                       .append(row.get("refundedAmount")).append("\r\n");
                }
            }
            case "BOOKINGS_SUMMARY" -> {
                csv.append("period,created,completed,completionRate,SEARCHING,ASSIGNED,EN_ROUTE,STARTED,COMPLETED,PAID,CANCELLED,NO_HELPER,DISPUTED,totalBookings,inProgress,cancelled,assigned,unassigned\r\n");
                Map<String, Object> data = generateBookingsSummaryData(params);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> periods = (List<Map<String, Object>>) data.get("periods");
                checkCsvSize(periods.size());
                for (Map<String, Object> row : periods) {
                    @SuppressWarnings("unchecked")
                    Map<String, Long> byStatus = (Map<String, Long>) row.get("byStatus");
                    csv.append(escapeCsvCell(String.valueOf(row.get("period")))).append(",")
                       .append(row.get("created")).append(",")
                       .append(row.get("completed")).append(",")
                       .append(row.get("completionRate") != null ? row.get("completionRate") : "").append(",")
                       .append(byStatus.get("SEARCHING")).append(",")
                       .append(byStatus.get("ASSIGNED")).append(",")
                       .append(byStatus.get("EN_ROUTE")).append(",")
                       .append(byStatus.get("STARTED")).append(",")
                       .append(byStatus.get("COMPLETED")).append(",")
                       .append(byStatus.get("PAID")).append(",")
                       .append(byStatus.get("CANCELLED")).append(",")
                       .append(byStatus.get("NO_HELPER")).append(",")
                       .append(byStatus.get("DISPUTED")).append(",")
                       .append(row.get("totalBookings")).append(",")
                       .append(row.get("inProgress")).append(",")
                       .append(row.get("cancelled")).append(",")
                       .append(row.get("assigned")).append(",")
                       .append(row.get("unassigned")).append("\r\n");
                }
            }
            case "CATEGORY_PERFORMANCE" -> {
                csv.append("categoryId,categoryName,bookings,completed,grossCollected,commission,avgBillableMinutes,avgHourlyRate,demandSharePercent\r\n");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = (List<Map<String, Object>>) generateCategoryPerformanceData(params, categoryId).get("categories");
                checkCsvSize(rows.size());
                for (Map<String, Object> row : rows) {
                    csv.append(row.get("categoryId")).append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("categoryName")))).append(",")
                       .append(row.get("bookings")).append(",")
                       .append(row.get("completed")).append(",")
                       .append(row.get("grossCollected")).append(",")
                       .append(row.get("commission")).append(",")
                       .append(row.get("avgBillableMinutes")).append(",")
                       .append(row.get("avgHourlyRate")).append(",")
                       .append(row.get("demandSharePercent")).append("\r\n");
                }
            }
            case "HELPER_PERFORMANCE" -> {
                csv.append("helperId,name,completedJobs,helperEarnings,ratingAverage,ratingCount,acceptanceRate,approvalStatus,activeJobHours,periodRatingAverage,periodRatingCount\r\n");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = (List<Map<String, Object>>) generateHelperPerformanceData(params, 0, MAX_CSV_ROWS, helperId).get("helpers");
                checkCsvSize(rows.size());
                for (Map<String, Object> row : rows) {
                    csv.append(row.get("helperId")).append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("name")))).append(",")
                       .append(row.get("completedJobs")).append(",")
                       .append(row.get("helperEarnings")).append(",")
                       .append(row.get("ratingAverage")).append(",")
                       .append(row.get("ratingCount")).append(",")
                       .append(row.get("acceptanceRate")).append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("approvalStatus")))).append(",")
                       .append(row.get("activeJobHours")).append(",")
                       .append(row.get("periodRatingAverage") != null ? row.get("periodRatingAverage") : "").append(",")
                       .append(row.get("periodRatingCount")).append("\r\n");
                }
            }
            case "PAYMENT_RECONCILIATION" -> {
                csv.append("paymentId,bookingId,issueCode,expected,actual\r\n");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = (List<Map<String, Object>>) generatePaymentReconciliationData(params, 0, MAX_CSV_ROWS).get("items");
                checkCsvSize(rows.size());
                for (Map<String, Object> row : rows) {
                    csv.append(row.get("paymentId") != null ? row.get("paymentId") : "").append(",")
                       .append(row.get("bookingId") != null ? row.get("bookingId") : "").append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("issueCode")))).append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("expected")))).append(",")
                       .append(escapeCsvCell(String.valueOf(row.get("actual")))).append("\r\n");
                }
            }
        }

        return csv.toString();
    }

    private void checkCsvSize(int rowCount) {
        if (rowCount > MAX_CSV_ROWS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_TOO_LARGE", "Report exceeds maximum allowed CSV size of 50,000 rows");
        }
    }

    private ValidatedParams validateAndResolveParams(String reportType, LocalDate from, LocalDate to, String groupBy) {
        if (reportType == null || !ALLOWED_TYPES.contains(reportType.trim().toUpperCase(Locale.ROOT))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_TYPE_UNKNOWN", "Unknown report type: " + reportType);
        }
        String type = reportType.trim().toUpperCase(Locale.ROOT);

        LocalDate toDate = to != null ? to : LocalDate.now(KOLKATA_ZONE);
        LocalDate fromDate = from != null ? from : toDate.minusDays(30);

        if (fromDate.isAfter(toDate)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_RANGE_INVALID", "'from' date must be on or before 'to' date");
        }
        if (ChronoUnit.DAYS.between(fromDate, toDate) > 366) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_RANGE_INVALID", "Date range must not exceed 366 days");
        }

        String group = groupBy != null ? groupBy.trim().toLowerCase(Locale.ROOT) : "day";
        if (!ALLOWED_GROUP_BY.contains(group)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "groupBy must be day, week, or month");
        }

        OffsetDateTime fromStart = fromDate.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();
        OffsetDateTime toEndExclusive = toDate.plusDays(1).atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();

        return new ValidatedParams(type, fromDate, toDate, fromStart, toEndExclusive, group);
    }

    private Map<String, Object> generateRevenueSummaryData(ValidatedParams params) {
        String pgTrunc = params.groupBy; // 'day', 'week', 'month'
        OffsetDateTime lastDayStart = params.toDate.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();

        String sql = """
            WITH series AS (
                SELECT to_char(gs, 'YYYY-MM-DD') as period_key
                FROM generate_series(
                    date_trunc('%s', ? AT TIME ZONE 'Asia/Kolkata'),
                    date_trunc('%s', ? AT TIME ZONE 'Asia/Kolkata'),
                    '1 %s'::interval
                ) gs
            ),
            periods AS (
                SELECT
                    to_char(date_trunc('%s', p.paid_at AT TIME ZONE 'Asia/Kolkata'), 'YYYY-MM-DD') as period_key,
                    count(*) as payments_succeeded,
                    COALESCE(SUM(p.amount), 0) as gross_collected,
                    COALESCE(SUM(COALESCE(p.fee_amount, 0) + COALESCE(p.fee_tax_amount, 0)), 0) as gateway_fees
                FROM payments p
                WHERE p.status = 'SUCCESS' AND p.paid_at >= ? AND p.paid_at < ?
                GROUP BY 1
            ),
            ledgers AS (
                SELECT
                    to_char(date_trunc('%s', p.paid_at AT TIME ZONE 'Asia/Kolkata'), 'YYYY-MM-DD') as period_key,
                    COALESCE(SUM(CASE WHEN le.entry_type = 'PLATFORM_COMMISSION' THEN le.amount ELSE 0 END), 0) as commission,
                    COALESCE(SUM(CASE WHEN le.entry_type = 'HELPER_EARNING' THEN le.amount ELSE 0 END), 0) as helper_earnings
                FROM ledger_entries le
                JOIN payments p ON p.id = le.payment_id
                WHERE p.status = 'SUCCESS' AND p.paid_at >= ? AND p.paid_at < ?
                GROUP BY 1
            ),
            refunds AS (
                SELECT
                    to_char(date_trunc('%s', p.updated_at AT TIME ZONE 'Asia/Kolkata'), 'YYYY-MM-DD') as period_key,
                    count(*) as refunded_count,
                    COALESCE(SUM(p.amount), 0) as refunded_amount
                FROM payments p
                WHERE p.status = 'REFUNDED' AND p.updated_at >= ? AND p.updated_at < ?
                GROUP BY 1
            )
            SELECT
                s.period_key,
                COALESCE(p.payments_succeeded, 0) as payments_succeeded,
                COALESCE(p.gross_collected, 0) as gross_collected,
                COALESCE(l.commission, 0) as platform_commission,
                COALESCE(p.gateway_fees, 0) as gateway_fees,
                COALESCE(l.helper_earnings, 0) as helper_earnings,
                COALESCE(r.refunded_count, 0) as refunded_count,
                COALESCE(r.refunded_amount, 0) as refunded_amount
            FROM series s
            LEFT JOIN periods p ON p.period_key = s.period_key
            LEFT JOIN ledgers l ON l.period_key = s.period_key
            LEFT JOIN refunds r ON r.period_key = s.period_key
            ORDER BY s.period_key ASC
            """.formatted(pgTrunc, pgTrunc, pgTrunc, pgTrunc, pgTrunc, pgTrunc);

        List<Map<String, Object>> periods = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    String period = rs.getString("period_key");
                    long succeeded = rs.getLong("payments_succeeded");
                    BigDecimal gross = toScaledBigDecimal(rs.getBigDecimal("gross_collected"));
                    BigDecimal commission = toScaledBigDecimal(rs.getBigDecimal("platform_commission"));
                    BigDecimal fees = toScaledBigDecimal(rs.getBigDecimal("gateway_fees"));
                    BigDecimal helperEarnings = toScaledBigDecimal(rs.getBigDecimal("helper_earnings"));
                    long refundedCount = rs.getLong("refunded_count");
                    BigDecimal refundedAmount = toScaledBigDecimal(rs.getBigDecimal("refunded_amount"));
                    BigDecimal avgValue = succeeded > 0
                            ? gross.divide(BigDecimal.valueOf(succeeded), 2, RoundingMode.HALF_UP)
                            : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("period", period);
                    map.put("paymentsSucceeded", succeeded);
                    map.put("grossCollected", gross);
                    map.put("platformCommission", commission);
                    map.put("gatewayFees", fees);
                    map.put("helperEarnings", helperEarnings);
                    map.put("averageBookingValue", avgValue);
                    map.put("refundedCount", refundedCount);
                    map.put("refundedAmount", refundedAmount);
                    return map;
                },
                params.fromStart, lastDayStart,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive
        );

        long totalSucceeded = 0;
        BigDecimal totalGross = BigDecimal.ZERO;
        BigDecimal totalCommission = BigDecimal.ZERO;
        BigDecimal totalFees = BigDecimal.ZERO;
        BigDecimal totalHelperEarnings = BigDecimal.ZERO;
        long totalRefundedCount = 0;
        BigDecimal totalRefundedAmount = BigDecimal.ZERO;

        for (Map<String, Object> p : periods) {
            totalSucceeded += (Long) p.get("paymentsSucceeded");
            totalGross = totalGross.add((BigDecimal) p.get("grossCollected"));
            totalCommission = totalCommission.add((BigDecimal) p.get("platformCommission"));
            totalFees = totalFees.add((BigDecimal) p.get("gatewayFees"));
            totalHelperEarnings = totalHelperEarnings.add((BigDecimal) p.get("helperEarnings"));
            totalRefundedCount += (Long) p.get("refundedCount");
            totalRefundedAmount = totalRefundedAmount.add((BigDecimal) p.get("refundedAmount"));
        }

        BigDecimal totalAvg = totalSucceeded > 0
                ? totalGross.divide(BigDecimal.valueOf(totalSucceeded), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("paymentsSucceeded", totalSucceeded);
        totals.put("grossCollected", totalGross.setScale(2, RoundingMode.HALF_UP));
        totals.put("platformCommission", totalCommission.setScale(2, RoundingMode.HALF_UP));
        totals.put("gatewayFees", totalFees.setScale(2, RoundingMode.HALF_UP));
        totals.put("helperEarnings", totalHelperEarnings.setScale(2, RoundingMode.HALF_UP));
        totals.put("averageBookingValue", totalAvg);
        totals.put("refundedCount", totalRefundedCount);
        totals.put("refundedAmount", totalRefundedAmount.setScale(2, RoundingMode.HALF_UP));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("periods", periods);
        response.put("totals", totals);
        return response;
    }

    private Map<String, Object> generateBookingsSummaryData(ValidatedParams params) {
        String pgTrunc = params.groupBy;

        String sql = """
            SELECT
                to_char(date_trunc('%s', b.created_at AT TIME ZONE 'Asia/Kolkata'), 'YYYY-MM-DD') as period_key,
                b.status::text as status,
                count(*) as cnt,
                count(*) FILTER (WHERE b.helper_id IS NOT NULL) as assigned_cnt,
                count(*) FILTER (WHERE b.helper_id IS NULL) as unassigned_cnt
            FROM bookings b
            WHERE b.created_at >= ? AND b.created_at < ?
            GROUP BY 1, b.status
            ORDER BY period_key ASC
            """.formatted(pgTrunc);

        Map<String, Map<String, Long>> periodMap = new LinkedHashMap<>();
        Map<String, Long> periodAssigned = new LinkedHashMap<>();
        Map<String, Long> periodUnassigned = new LinkedHashMap<>();

        jdbcTemplate.query(sql, rs -> {
            String period = rs.getString("period_key");
            String status = rs.getString("status");
            long cnt = rs.getLong("cnt");
            long assignedCnt = rs.getLong("assigned_cnt");
            long unassignedCnt = rs.getLong("unassigned_cnt");

            periodMap.computeIfAbsent(period, k -> newStatusMap()).put(status, cnt);
            periodAssigned.merge(period, assignedCnt, Long::sum);
            periodUnassigned.merge(period, unassignedCnt, Long::sum);
        }, params.fromStart, params.toEndExclusive);

        Map<String, Long> totalByStatus = newStatusMap();
        long totalAssigned = 0;
        long totalUnassigned = 0;

        List<Map<String, Object>> periods = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> entry : periodMap.entrySet()) {
            String period = entry.getKey();
            Map<String, Long> byStatus = entry.getValue();
            byStatus.forEach((k, v) -> totalByStatus.merge(k, v, Long::sum));

            long created = byStatus.values().stream().mapToLong(Long::longValue).sum();
            long completed = byStatus.get("COMPLETED") + byStatus.get("PAID");
            long cancelled = byStatus.get("CANCELLED");
            long inProgress = byStatus.get("ASSIGNED") + byStatus.get("EN_ROUTE") + byStatus.get("STARTED");
            long assigned = periodAssigned.getOrDefault(period, 0L);
            long unassigned = periodUnassigned.getOrDefault(period, 0L);
            totalAssigned += assigned;
            totalUnassigned += unassigned;

            Map<String, Object> map = new LinkedHashMap<>();
            map.put("period", period);
            map.put("totalBookings", created);
            map.put("created", created);
            map.put("completed", completed);
            map.put("cancelled", cancelled);
            map.put("inProgress", inProgress);
            map.put("assigned", assigned);
            map.put("unassigned", unassigned);
            map.put("completionRate", computeCompletionRate(created, completed, cancelled, byStatus.get("NO_HELPER")));
            map.put("byStatus", byStatus);
            periods.add(map);
        }

        long totalCreated = totalByStatus.values().stream().mapToLong(Long::longValue).sum();
        long totalCompleted = totalByStatus.get("COMPLETED") + totalByStatus.get("PAID");
        long totalCancelled = totalByStatus.get("CANCELLED");
        long totalInProgress = totalByStatus.get("ASSIGNED") + totalByStatus.get("EN_ROUTE") + totalByStatus.get("STARTED");

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("totalBookings", totalCreated);
        totals.put("created", totalCreated);
        totals.put("completed", totalCompleted);
        totals.put("cancelled", totalCancelled);
        totals.put("inProgress", totalInProgress);
        totals.put("assigned", totalAssigned);
        totals.put("unassigned", totalUnassigned);
        totals.put("completionRate", computeCompletionRate(totalCreated, totalCompleted, totalCancelled, totalByStatus.get("NO_HELPER")));
        totals.put("byStatus", totalByStatus);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("periods", periods);
        result.put("totals", totals);
        return result;
    }

    private Map<String, Object> generateCategoryPerformanceData(ValidatedParams params, Long categoryId) {
        List<Object> queryParams = new ArrayList<>();
        queryParams.add(params.fromStart);
        queryParams.add(params.toEndExclusive);

        String categoryFilter = "";
        if (categoryId != null) {
            categoryFilter = " WHERE c.id = ? ";
            queryParams.add(categoryId);
        }

        String sql = """
            WITH scoped_bookings AS (
                SELECT b.id, b.category_id, b.status, b.hourly_rate_snapshot
                FROM bookings b
                WHERE b.created_at >= ? AND b.created_at < ?
            ),
            booking_agg AS (
                SELECT
                    sb.category_id,
                    count(*) as total_bookings,
                    count(*) FILTER (WHERE sb.status IN ('COMPLETED', 'PAID')) as completed_bookings,
                    COALESCE(AVG(sb.hourly_rate_snapshot), 0) as avg_hourly_rate
                FROM scoped_bookings sb
                GROUP BY sb.category_id
            ),
            payment_agg AS (
                SELECT
                    sb.category_id,
                    COALESCE(SUM(p.amount), 0) as gross_collected
                FROM scoped_bookings sb
                JOIN payments p ON p.booking_id = sb.id AND p.status = 'SUCCESS'
                GROUP BY sb.category_id
            ),
            billing_agg AS (
                SELECT
                    sb.category_id,
                    COALESCE(SUM(br.commission_amount), 0) as commission,
                    COALESCE(AVG(br.billable_minutes), 0.0) as avg_billable_minutes
                FROM scoped_bookings sb
                JOIN billing_records br ON br.booking_id = sb.id
                GROUP BY sb.category_id
            )
            SELECT
                c.id as category_id,
                c.name as category_name,
                COALESCE(ba.total_bookings, 0) as total_bookings,
                COALESCE(ba.completed_bookings, 0) as completed_bookings,
                COALESCE(pa.gross_collected, 0) as gross_collected,
                COALESCE(bla.commission, 0) as commission,
                COALESCE(bla.avg_billable_minutes, 0.0) as avg_billable_minutes,
                COALESCE(ba.avg_hourly_rate, 0) as avg_hourly_rate
            FROM categories c
            LEFT JOIN booking_agg ba ON ba.category_id = c.id
            LEFT JOIN payment_agg pa ON pa.category_id = c.id
            LEFT JOIN billing_agg bla ON bla.category_id = c.id
            """ + categoryFilter + """
            ORDER BY total_bookings DESC, c.id ASC
            """;

        List<Map<String, Object>> categories = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("categoryId", rs.getLong("category_id"));
            map.put("categoryName", rs.getString("category_name"));
            map.put("bookings", rs.getLong("total_bookings"));
            map.put("completed", rs.getLong("completed_bookings"));
            map.put("grossCollected", toScaledBigDecimal(rs.getBigDecimal("gross_collected")));
            map.put("commission", toScaledBigDecimal(rs.getBigDecimal("commission")));
            map.put("avgBillableMinutes", BigDecimal.valueOf(rs.getDouble("avg_billable_minutes")).setScale(2, RoundingMode.HALF_UP).doubleValue());
            map.put("avgHourlyRate", toScaledBigDecimal(rs.getBigDecimal("avg_hourly_rate")));
            return map;
        }, queryParams.toArray());

        long totalBookings = categories.stream()
                .mapToLong(c -> (Long) c.get("bookings"))
                .sum();
        for (Map<String, Object> cat : categories) {
            long count = (Long) cat.get("bookings");
            BigDecimal share = totalBookings > 0
                    ? BigDecimal.valueOf(count)
                            .multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(totalBookings), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            cat.put("demandSharePercent", share);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("categories", categories);
        return result;
    }

    private Map<String, Object> generateHelperPerformanceData(ValidatedParams params, int page, int size, Long helperId) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> queryParams = new ArrayList<>();

        if (helperId != null) {
            where.append(" AND hp.user_id = ? ");
            queryParams.add(helperId);
        }

        String sql = """
            SELECT
                hp.user_id as helper_id,
                hp.full_name as name,
                hp.approval_status::text as approval_status,
                hp.rating_average,
                hp.rating_count,
                hp.acceptance_rate,
                COALESCE(b_stats.completed_jobs, 0) as completed_jobs,
                COALESCE(b_stats.active_job_hours, 0) as active_job_hours,
                COALESCE(l_stats.helper_earnings, 0) as helper_earnings,
                r_stats.period_rating_avg,
                COALESCE(r_stats.period_rating_count, 0) as period_rating_count
            FROM helper_profiles hp
            LEFT JOIN (
                SELECT
                    b.helper_id,
                    count(*) as completed_jobs,
                    COALESCE(SUM(
                        CASE
                            WHEN js.started_at IS NOT NULL AND js.ended_at IS NOT NULL
                                THEN EXTRACT(EPOCH FROM (js.ended_at - js.started_at)) / 3600.0
                            WHEN br.actual_minutes IS NOT NULL
                                THEN br.actual_minutes / 60.0
                            ELSE 0
                        END
                    ), 0) as active_job_hours
                FROM bookings b
                LEFT JOIN job_sessions js ON js.booking_id = b.id
                LEFT JOIN billing_records br ON br.booking_id = b.id
                WHERE b.status IN ('COMPLETED', 'PAID') AND b.created_at >= ? AND b.created_at < ?
                GROUP BY b.helper_id
            ) b_stats ON b_stats.helper_id = hp.user_id
            LEFT JOIN (
                SELECT le.user_id, SUM(le.amount) as helper_earnings
                FROM ledger_entries le
                WHERE le.entry_type = 'HELPER_EARNING' AND le.created_at >= ? AND le.created_at < ?
                GROUP BY le.user_id
            ) l_stats ON l_stats.user_id = hp.user_id
            LEFT JOIN (
                SELECT
                    r.to_user_id as helper_id,
                    AVG(r.score)::numeric(5,2) as period_rating_avg,
                    count(*) as period_rating_count
                FROM ratings r
                WHERE r.is_hidden = false AND r.created_at >= ? AND r.created_at < ?
                GROUP BY r.to_user_id
            ) r_stats ON r_stats.helper_id = hp.user_id
            """ + where + " ORDER BY helper_earnings DESC, completed_jobs DESC, hp.user_id ASC LIMIT ? OFFSET ?";

        List<Object> allParams = new ArrayList<>();
        allParams.add(params.fromStart);
        allParams.add(params.toEndExclusive);
        allParams.add(params.fromStart);
        allParams.add(params.toEndExclusive);
        allParams.add(params.fromStart);
        allParams.add(params.toEndExclusive);
        allParams.addAll(queryParams);
        allParams.add(size);
        allParams.add((long) page * size);

        List<Map<String, Object>> helpers = jdbcTemplate.query(sql, (rs, rowNum) -> {
            long periodRatingCount = rs.getLong("period_rating_count");
            BigDecimal periodRatingAvg = rs.getBigDecimal("period_rating_avg");

            Map<String, Object> map = new LinkedHashMap<>();
            map.put("helperId", rs.getLong("helper_id"));
            map.put("name", rs.getString("name"));
            map.put("completedJobs", rs.getLong("completed_jobs"));
            map.put("helperEarnings", toScaledBigDecimal(rs.getBigDecimal("helper_earnings")));
            map.put("ratingAverage", toScaledBigDecimal(rs.getBigDecimal("rating_average")));
            map.put("ratingCount", rs.getInt("rating_count"));
            map.put("acceptanceRate", toScaledBigDecimal(rs.getBigDecimal("acceptance_rate")));
            map.put("approvalStatus", rs.getString("approval_status"));
            map.put("activeJobHours", toScaledBigDecimal(rs.getBigDecimal("active_job_hours")));
            map.put("periodRatingAverage", periodRatingCount > 0 && periodRatingAvg != null
                    ? periodRatingAvg.setScale(2, RoundingMode.HALF_UP)
                    : null);
            map.put("periodRatingCount", periodRatingCount);
            return map;
        }, allParams.toArray());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("helpers", helpers);
        result.put("page", page);
        result.put("size", size);
        return result;
    }

    private Map<String, Object> generatePaymentReconciliationData(ValidatedParams params, int page, int size) {
        String discrepanciesCte = """
            WITH discrepancies AS (
                -- 1. SUCCESS payments with missing ledger rows
                SELECT p.id as payment_id, p.booking_id, 'MISSING_LEDGER_ENTRIES' as issue_code,
                       'ledger_entries >= 1' as expected, '0 entries found' as actual
                FROM payments p
                WHERE p.status = 'SUCCESS' AND p.paid_at >= ? AND p.paid_at < ?
                  AND NOT EXISTS (SELECT 1 FROM ledger_entries le WHERE le.payment_id = p.id)

                UNION ALL

                -- 2. Ledger CUSTOMER_PAYMENT != payments.amount
                SELECT p.id as payment_id, p.booking_id, 'LEDGER_AMOUNT_MISMATCH' as issue_code,
                       p.amount::text as expected, COALESCE(le.amount, 0)::text as actual
                FROM payments p
                JOIN ledger_entries le ON le.payment_id = p.id AND le.entry_type = 'CUSTOMER_PAYMENT'
                WHERE p.status = 'SUCCESS' AND p.paid_at >= ? AND p.paid_at < ?
                  AND le.amount <> p.amount

                UNION ALL

                -- 3. SUCCESS payments whose booking is not PAID
                SELECT p.id as payment_id, p.booking_id, 'BOOKING_NOT_PAID' as issue_code,
                       'PAID' as expected, b.status::text as actual
                FROM payments p
                JOIN bookings b ON b.id = p.booking_id
                WHERE p.status = 'SUCCESS' AND p.paid_at >= ? AND p.paid_at < ?
                  AND b.status <> 'PAID'

                UNION ALL

                -- 4. PAID bookings with no SUCCESS payment
                SELECT NULL as payment_id, b.id as booking_id, 'UNPAID_PAID_BOOKING' as issue_code,
                       'SUCCESS payment exists' as expected, 'No SUCCESS payment' as actual
                FROM bookings b
                WHERE b.status = 'PAID' AND b.created_at >= ? AND b.created_at < ?
                  AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.booking_id = b.id AND p.status = 'SUCCESS')

                UNION ALL

                -- 5. Payments stuck in CREATED or PENDING for more than 24 hours
                SELECT p.id as payment_id, p.booking_id, 'STUCK_PAYMENT' as issue_code,
                       'Terminal status' as expected, p.status::text as actual
                FROM payments p
                WHERE p.status IN ('CREATED', 'PENDING') AND p.created_at >= ? AND p.created_at < ?
                  AND p.created_at < NOW() - INTERVAL '24 hours'
            )
            """;

        String itemsSql = discrepanciesCte + """
            SELECT payment_id, booking_id, issue_code, expected, actual
            FROM discrepancies
            ORDER BY booking_id ASC
            LIMIT ? OFFSET ?
            """;

        List<Map<String, Object>> items = jdbcTemplate.query(itemsSql, (rs, rowNum) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("paymentId", rs.getObject("payment_id", Long.class));
            map.put("bookingId", rs.getObject("booking_id", Long.class));
            map.put("issueCode", rs.getString("issue_code"));
            map.put("expected", rs.getString("expected"));
            map.put("actual", rs.getString("actual"));
            return map;
        }, params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           size, (long) page * size);

        String countSql = discrepanciesCte + " SELECT count(*) FROM discrepancies";
        Long discrepancyCount = jdbcTemplate.queryForObject(countSql, Long.class,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive);

        String summarySql = """
            SELECT
                count(*) FILTER (WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?) as succeeded_count,
                COALESCE(SUM(amount) FILTER (WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?), 0) as succeeded_amount,
                COALESCE(SUM(COALESCE(fee_amount, 0) + COALESCE(fee_tax_amount, 0)) FILTER (WHERE status = 'SUCCESS' AND paid_at >= ? AND paid_at < ?), 0) as processing_fees,
                count(*) FILTER (WHERE status = 'FAILED' AND created_at >= ? AND created_at < ?) as failed_count,
                COALESCE(SUM(amount) FILTER (WHERE status = 'FAILED' AND created_at >= ? AND created_at < ?), 0) as failed_amount,
                count(*) FILTER (WHERE status = 'REFUNDED' AND updated_at >= ? AND updated_at < ?) as refunded_count,
                COALESCE(SUM(amount) FILTER (WHERE status = 'REFUNDED' AND updated_at >= ? AND updated_at < ?), 0) as refunded_amount
            FROM payments
            """;

        Map<String, Object> summary = jdbcTemplate.queryForObject(summarySql, (rs, rowNum) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("succeededCount", rs.getLong("succeeded_count"));
            map.put("succeededAmount", toScaledBigDecimal(rs.getBigDecimal("succeeded_amount")));
            map.put("processingFees", toScaledBigDecimal(rs.getBigDecimal("processing_fees")));
            map.put("failedCount", rs.getLong("failed_count"));
            map.put("failedAmount", toScaledBigDecimal(rs.getBigDecimal("failed_amount")));
            map.put("refundedCount", rs.getLong("refunded_count"));
            map.put("refundedAmount", toScaledBigDecimal(rs.getBigDecimal("refunded_amount")));
            map.put("discrepancyCount", discrepancyCount != null ? discrepancyCount : 0L);
            map.put("settlementTrackingAvailable", false);
            map.put("settlementNote", "Gateway settlement tracking is unavailable until Razorpay settlement API or webhook persistence is integrated.");
            return map;
        }, params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive,
           params.fromStart, params.toEndExclusive);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("page", page);
        result.put("size", size);
        result.put("summary", summary);
        return result;
    }

    private BigDecimal toScaledBigDecimal(BigDecimal value) {
        return value != null
                ? value.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    private Map<String, Long> newStatusMap() {
        Map<String, Long> map = new LinkedHashMap<>();
        for (String s : List.of("SEARCHING", "ASSIGNED", "EN_ROUTE", "STARTED", "COMPLETED", "PAID", "CANCELLED", "NO_HELPER", "DISPUTED")) {
            map.put(s, 0L);
        }
        return map;
    }

    private Double computeCompletionRate(long created, long completed, long cancelled, long noHelper) {
        long denominator = created - cancelled - noHelper;
        if (denominator <= 0) {
            return null;
        }
        return BigDecimal.valueOf((double) completed / denominator)
                .setScale(4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private String escapeCsvCell(String value) {
        if (value == null) {
            return "";
        }
        String cell = value;
        // CSV Injection Protection: prefix with ' if starts with =, +, -, @, \t, \r
        if (cell.startsWith("=") || cell.startsWith("+") || cell.startsWith("-") || cell.startsWith("@") || cell.startsWith("\t") || cell.startsWith("\r")) {
            cell = "'" + cell;
        }
        // RFC-4180 quoting
        if (cell.contains(",") || cell.contains("\"") || cell.contains("\n") || cell.contains("\r")) {
            cell = "\"" + cell.replace("\"", "\"\"") + "\"";
        }
        return cell;
    }

    private Map<String, String> getDefinitionsForType(String type) {
        return switch (type) {
            case "REVENUE_SUMMARY" -> Map.of(
                    "paymentsSucceeded", "Count of successful payment transactions in the period",
                    "grossCollected", "Total monetary volume collected from customers in the period",
                    "platformCommission", "Commission retained by the platform from completed bookings",
                    "gatewayFees", "Processing fees and taxes deducted by payment gateways",
                    "helperEarnings", "Net earnings disbursed or payable to helpers",
                    "averageBookingValue", "Average gross volume per successful payment",
                    "refundedCount", "Count of refunded payment transactions in the period",
                    "refundedAmount", "Total monetary volume of refunded payments in the period"
            );
            case "BOOKINGS_SUMMARY" -> Map.ofEntries(
                    Map.entry("totalBookings", "Total bookings created within the period"),
                    Map.entry("created", "Total bookings created within the period"),
                    Map.entry("completed", "Bookings reaching COMPLETED or PAID status"),
                    Map.entry("cancelled", "Bookings with CANCELLED status"),
                    Map.entry("inProgress", "Bookings currently in ASSIGNED, EN_ROUTE, or STARTED status"),
                    Map.entry("assigned", "Bookings with an assigned helper"),
                    Map.entry("unassigned", "Bookings without an assigned helper"),
                    Map.entry("completionRate", "Ratio of completed bookings to effective created bookings (created - cancelled - noHelper)"),
                    Map.entry("byStatus", "Breakdown of booking volume across all life cycle statuses")
            );
            case "CATEGORY_PERFORMANCE" -> Map.of(
                    "bookings", "Total bookings created in category during period",
                    "completed", "Completed bookings in category during period",
                    "grossCollected", "Gross customer payment volume for category",
                    "commission", "Platform commission generated by category",
                    "avgBillableMinutes", "Average billable service duration in minutes",
                    "avgHourlyRate", "Average hourly rate snapshot across bookings in category",
                    "demandSharePercent", "Percentage share of total bookings in the period"
            );
            case "HELPER_PERFORMANCE" -> Map.of(
                    "completedJobs", "Count of completed jobs by helper within period",
                    "helperEarnings", "Net helper earnings ledger entries in period",
                    "ratingAverage", "Current average customer review score (1.00 - 5.00)",
                    "acceptanceRate", "Historical job offer acceptance percentage",
                    "activeJobHours", "Verified job-execution hours from job_sessions or billing_records",
                    "periodRatingAverage", "Average visible customer rating received within the period",
                    "periodRatingCount", "Count of visible customer ratings received within the period"
            );
            case "PAYMENT_RECONCILIATION" -> Map.of(
                    "MISSING_LEDGER_ENTRIES", "Payment succeeded but no immutable ledger records exist",
                    "LEDGER_AMOUNT_MISMATCH", "Customer payment amount does not balance with ledger entries",
                    "BOOKING_NOT_PAID", "Payment marked SUCCESS but associated booking status is not PAID",
                    "UNPAID_PAID_BOOKING", "Booking marked PAID but no SUCCESS payment record found",
                    "STUCK_PAYMENT", "Payment remained in CREATED or PENDING status for over 24 hours",
                    "summary", "Period totals for succeeded, failed, refunded payments, fees, and settlement availability"
            );
            default -> Collections.emptyMap();
        };
    }

    private record ValidatedParams(
            String type,
            LocalDate fromDate,
            LocalDate toDate,
            OffsetDateTime fromStart,
            OffsetDateTime toEndExclusive,
            String groupBy
    ) {}
}
