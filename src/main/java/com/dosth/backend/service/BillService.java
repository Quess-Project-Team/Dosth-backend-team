package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.BillingRecordDto;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BillService {

    private final JdbcTemplate jdbcTemplate;

    public BillService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static final RowMapper<BillingRecordDto> BILLING_MAPPER = (rs, rowNum) -> new BillingRecordDto(
            rs.getLong("id"),
            rs.getLong("booking_id"),
            rs.getInt("actual_minutes"),
            rs.getInt("billable_minutes"),
            rs.getBigDecimal("hourly_rate_snapshot"),
            rs.getBigDecimal("minimum_hours_snapshot"),
            rs.getBigDecimal("subtotal_amount"),
            rs.getBigDecimal("commission_percent_snapshot"),
            rs.getBigDecimal("commission_amount"),
            rs.getBigDecimal("total_amount"),
            rs.getTimestamp("calculated_at").toInstant()
    );

    public Optional<BillingRecordDto> findBillByBookingId(Long bookingId) {
        String sql = """
            SELECT id, booking_id, actual_minutes, billable_minutes, hourly_rate_snapshot,
                   minimum_hours_snapshot, subtotal_amount, commission_percent_snapshot,
                   commission_amount, total_amount, calculated_at
            FROM billing_records
            WHERE booking_id = ?
            """;
        List<BillingRecordDto> list = jdbcTemplate.query(sql, BILLING_MAPPER, bookingId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    @Transactional
    public BillingRecordDto getOrCreateBill(Long bookingId) {
        Optional<BillingRecordDto> existing = findBillByBookingId(bookingId);
        if (existing.isPresent()) {
            return existing.get();
        }

        String bookingSql = """
            SELECT b.hourly_rate_snapshot, b.minimum_hours_snapshot, b.commission_percent_snapshot,
                   b.estimated_hours,
                   js.started_at, js.ended_at
            FROM bookings b
            LEFT JOIN job_sessions js ON js.booking_id = b.id
            WHERE b.id = ?
            """;

        List<BillingData> dataList = jdbcTemplate.query(bookingSql, (rs, rowNum) -> {
            BigDecimal hourlyRate = rs.getBigDecimal("hourly_rate_snapshot");
            BigDecimal minHours = rs.getBigDecimal("minimum_hours_snapshot");
            BigDecimal commPercent = rs.getBigDecimal("commission_percent_snapshot");
            BigDecimal estHours = rs.getBigDecimal("estimated_hours");
            java.sql.Timestamp startedAt = rs.getTimestamp("started_at");
            java.sql.Timestamp endedAt = rs.getTimestamp("ended_at");

            int actualMinutes = 0;
            if (startedAt != null && endedAt != null) {
                long diffMs = endedAt.getTime() - startedAt.getTime();
                actualMinutes = (int) Math.max(0, diffMs / 60000L);
            } else if (estHours != null) {
                actualMinutes = estHours.multiply(BigDecimal.valueOf(60)).setScale(0, RoundingMode.HALF_UP).intValue();
            }

            return new BillingData(hourlyRate, minHours, commPercent, actualMinutes);
        }, bookingId);

        if (dataList.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found");
        }

        BillingData data = dataList.get(0);
        BillCalculator.CalculatedBill calc = BillCalculator.calculate(
                data.actualMinutes(),
                data.hourlyRate(),
                data.minHours(),
                data.commPercent()
        );

        String insertSql = """
            INSERT INTO billing_records (
                booking_id, actual_minutes, billable_minutes, hourly_rate_snapshot,
                minimum_hours_snapshot, subtotal_amount, commission_percent_snapshot,
                commission_amount, total_amount, calculated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
            ON CONFLICT (booking_id) DO NOTHING
            """;

        jdbcTemplate.update(insertSql,
                bookingId,
                calc.actualMinutes(),
                calc.billableMinutes(),
                calc.hourlyRate(),
                calc.minimumHours(),
                calc.subtotal(),
                calc.commissionPercent(),
                calc.commissionAmount(),
                calc.totalAmount()
        );

        return findBillByBookingId(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Failed to retrieve billing record"));
    }

    private record BillingData(
            BigDecimal hourlyRate,
            BigDecimal minHours,
            BigDecimal commPercent,
            int actualMinutes
    ) {
    }
}
