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
                csv.append("period,paymentsSucceeded,grossCollected,platformCommission,gatewayFees,helperEarnings,averageBookingValue\r\n");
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
                       .append(row.get("averageBookingValue")).append("\r\n");
                }
            }
            case "BOOKINGS_SUMMARY" -> {
                csv.append("period,created,completed,completionRate,SEARCHING,ASSIGNED,EN_ROUTE,STARTED,COMPLETED,PAID,CANCELLED,NO_HELPER,DISPUTED\r\n");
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
                       .append(byStatus.get("DISPUTED")).append("\r\n");
                }
            }
            case "CATEGORY_PERFORMANCE" -> {
                csv.append("categoryId,categoryName,bookings,completed,grossCollected,commission,avgBillableMinutes\r\n");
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
                       .append(row.get("avgBillableMinutes")).append("\r\n");
                }
            }
            case "HELPER_PERFORMANCE" -> {
                csv.append("helperId,name,completedJobs,helperEarnings,ratingAverage,ratingCount,acceptanceRate,approvalStatus\r\n");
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
                       .append(escapeCsvCell(String.valueOf(row.get("approvalStatus")))).append("\r\n");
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

        String sql = """
            WITH periods AS (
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
            )
            SELECT
                p.period_key,
                p.payments_succeeded,
                p.gross_collected,
                COALESCE(l.commission, 0) as platform_commission,
                p.gateway_fees,
                COALESCE(l.helper_earnings, 0) as helper_earnings
            FROM periods p
            LEFT JOIN ledgers l ON l.period_key = p.period_key
            ORDER BY p.period_key ASC
            """.formatted(pgTrunc, pgTrunc);

        List<Map<String, Object>> periods = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    String period = rs.getString("period_key");
                    long succeeded = rs.getLong("payments_succeeded");
                    BigDecimal gross = rs.getBigDecimal("gross_collected").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal commission = rs.getBigDecimal("platform_commission").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal fees = rs.getBigDecimal("gateway_fees").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal helperEarnings = rs.getBigDecimal("helper_earnings").setScale(2, RoundingMode.HALF_UP);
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
                    return map;
                },
                params.fromStart, params.toEndExclusive,
                params.fromStart, params.toEndExclusive
        );

        long totalSucceeded = 0;
        BigDecimal totalGross = BigDecimal.ZERO;
        BigDecimal totalCommission = BigDecimal.ZERO;
        BigDecimal totalFees = BigDecimal.ZERO;
        BigDecimal totalHelperEarnings = BigDecimal.ZERO;

        for (Map<String, Object> p : periods) {
            totalSucceeded += (Long) p.get("paymentsSucceeded");
            totalGross = totalGross.add((BigDecimal) p.get("grossCollected"));
            totalCommission = totalCommission.add((BigDecimal) p.get("platformCommission"));
            totalFees = totalFees.add((BigDecimal) p.get("gatewayFees"));
            totalHelperEarnings = totalHelperEarnings.add((BigDecimal) p.get("helperEarnings"));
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
                count(*) as cnt
            FROM bookings b
            WHERE b.created_at >= ? AND b.created_at < ?
            GROUP BY 1, b.status
            ORDER BY period_key ASC
            """.formatted(pgTrunc);

        Map<String, Map<String, Long>> periodMap = new LinkedHashMap<>();

        jdbcTemplate.query(sql, rs -> {
            String period = rs.getString("period_key");
            String status = rs.getString("status");
            long cnt = rs.getLong("cnt");

            periodMap.computeIfAbsent(period, k -> {
                Map<String, Long> map = new LinkedHashMap<>();
                for (String s : List.of("SEARCHING", "ASSIGNED", "EN_ROUTE", "STARTED", "COMPLETED", "PAID", "CANCELLED", "NO_HELPER", "DISPUTED")) {
                    map.put(s, 0L);
                }
                return map;
            }).put(status, cnt);
        }, params.fromStart, params.toEndExclusive);

        List<Map<String, Object>> periods = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> entry : periodMap.entrySet()) {
            String period = entry.getKey();
            Map<String, Long> byStatus = entry.getValue();

            long created = byStatus.values().stream().mapToLong(Long::longValue).sum();
            long completed = byStatus.get("COMPLETED") + byStatus.get("PAID");
            long cancelled = byStatus.get("CANCELLED");
            long noHelper = byStatus.get("NO_HELPER");
            long denominator = created - cancelled - noHelper;

            Double completionRate = null;
            if (denominator > 0) {
                completionRate = BigDecimal.valueOf((double) completed / denominator)
                        .setScale(4, RoundingMode.HALF_UP)
                        .doubleValue();
            }

            Map<String, Object> map = new LinkedHashMap<>();
            map.put("period", period);
            map.put("created", created);
            map.put("completed", completed);
            map.put("completionRate", completionRate);
            map.put("byStatus", byStatus);
            periods.add(map);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("periods", periods);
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
            SELECT
                c.id as category_id,
                c.name as category_name,
                count(b.id) as total_bookings,
                count(CASE WHEN b.status IN ('COMPLETED', 'PAID') THEN 1 END) as completed_bookings,
                COALESCE(SUM(p.amount), 0) as gross_collected,
                COALESCE(SUM(br.commission_amount), 0) as commission,
                COALESCE(AVG(br.billable_minutes), 0.0) as avg_billable_minutes
            FROM categories c
            LEFT JOIN bookings b ON b.category_id = c.id AND b.created_at >= ? AND b.created_at < ?
            LEFT JOIN payments p ON p.booking_id = b.id AND p.status = 'SUCCESS'
            LEFT JOIN billing_records br ON br.booking_id = b.id
            """ + categoryFilter + """
            GROUP BY c.id, c.name
            ORDER BY total_bookings DESC, c.id ASC
            """;

        List<Map<String, Object>> categories = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("categoryId", rs.getLong("category_id"));
            map.put("categoryName", rs.getString("category_name"));
            map.put("bookings", rs.getLong("total_bookings"));
            map.put("completed", rs.getLong("completed_bookings"));
            map.put("grossCollected", rs.getBigDecimal("gross_collected").setScale(2, RoundingMode.HALF_UP));
            map.put("commission", rs.getBigDecimal("commission").setScale(2, RoundingMode.HALF_UP));
            map.put("avgBillableMinutes", BigDecimal.valueOf(rs.getDouble("avg_billable_minutes")).setScale(2, RoundingMode.HALF_UP).doubleValue());
            return map;
        }, queryParams.toArray());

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
                COALESCE(l_stats.helper_earnings, 0) as helper_earnings
            FROM helper_profiles hp
            LEFT JOIN (
                SELECT b.helper_id, count(*) as completed_jobs
                FROM bookings b
                WHERE b.status IN ('COMPLETED', 'PAID') AND b.created_at >= ? AND b.created_at < ?
                GROUP BY b.helper_id
            ) b_stats ON b_stats.helper_id = hp.user_id
            LEFT JOIN (
                SELECT le.user_id, SUM(le.amount) as helper_earnings
                FROM ledger_entries le
                WHERE le.entry_type = 'HELPER_EARNING' AND le.created_at >= ? AND le.created_at < ?
                GROUP BY le.user_id
            ) l_stats ON l_stats.user_id = hp.user_id
            """ + where + " ORDER BY helper_earnings DESC, completed_jobs DESC, hp.user_id ASC LIMIT ? OFFSET ?";

        List<Object> allParams = new ArrayList<>();
        allParams.add(params.fromStart);
        allParams.add(params.toEndExclusive);
        allParams.add(params.fromStart);
        allParams.add(params.toEndExclusive);
        allParams.addAll(queryParams);
        allParams.add(size);
        allParams.add((long) page * size);

        List<Map<String, Object>> helpers = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("helperId", rs.getLong("helper_id"));
            map.put("name", rs.getString("name"));
            map.put("completedJobs", rs.getLong("completed_jobs"));
            map.put("helperEarnings", rs.getBigDecimal("helper_earnings").setScale(2, RoundingMode.HALF_UP));
            map.put("ratingAverage", rs.getBigDecimal("rating_average").setScale(2, RoundingMode.HALF_UP));
            map.put("ratingCount", rs.getInt("rating_count"));
            map.put("acceptanceRate", rs.getBigDecimal("acceptance_rate").setScale(2, RoundingMode.HALF_UP));
            map.put("approvalStatus", rs.getString("approval_status"));
            return map;
        }, allParams.toArray());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("helpers", helpers);
        result.put("page", page);
        result.put("size", size);
        return result;
    }

    private Map<String, Object> generatePaymentReconciliationData(ValidatedParams params, int page, int size) {
        String sql = """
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

            ORDER BY booking_id ASC
            LIMIT ? OFFSET ?
            """;

        List<Map<String, Object>> items = jdbcTemplate.query(sql, (rs, rowNum) -> {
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

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("page", page);
        result.put("size", size);
        return result;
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
                    "averageBookingValue", "Average gross volume per successful payment"
            );
            case "BOOKINGS_SUMMARY" -> Map.of(
                    "created", "Total bookings created within the period",
                    "completed", "Bookings reaching COMPLETED or PAID status",
                    "completionRate", "Ratio of completed bookings to effective created bookings (created - cancelled - noHelper)",
                    "byStatus", "Breakdown of booking volume across all life cycle statuses"
            );
            case "CATEGORY_PERFORMANCE" -> Map.of(
                    "bookings", "Total bookings created in category during period",
                    "completed", "Completed bookings in category during period",
                    "grossCollected", "Gross customer payment volume for category",
                    "commission", "Platform commission generated by category",
                    "avgBillableMinutes", "Average billable service duration in minutes"
            );
            case "HELPER_PERFORMANCE" -> Map.of(
                    "completedJobs", "Count of completed jobs by helper within period",
                    "helperEarnings", "Net helper earnings ledger entries in period",
                    "ratingAverage", "Current average customer review score (1.00 - 5.00)",
                    "acceptanceRate", "Historical job offer acceptance percentage"
            );
            case "PAYMENT_RECONCILIATION" -> Map.of(
                    "MISSING_LEDGER_ENTRIES", "Payment succeeded but no immutable ledger records exist",
                    "LEDGER_AMOUNT_MISMATCH", "Customer payment amount does not balance with ledger entries",
                    "BOOKING_NOT_PAID", "Payment marked SUCCESS but associated booking status is not PAID",
                    "UNPAID_PAID_BOOKING", "Booking marked PAID but no SUCCESS payment record found",
                    "STUCK_PAYMENT", "Payment remained in CREATED or PENDING status for over 24 hours"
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
