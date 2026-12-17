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
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.dynamic.DynamicFinancialSnapshot dynamic;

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
        lockBooking(bookingId);
        Optional<BillingRecordDto> existing = findBillByBookingId(bookingId);
        if (existing.isPresent()) {
            return existing.get();
        }
        String status=jdbcTemplate.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,bookingId);
        if(!java.util.Set.of("COMPLETED","PAID","DISPUTED").contains(status))throw new ApiException(HttpStatus.CONFLICT,"BILL_NOT_READY","A final bill requires a completed job");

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
        var dynamicBill=dynamic==null?Optional.<BillingRecordDto>empty():dynamic.bill(bookingId,data.actualMinutes(),data.hourlyRate(),data.minHours(),data.commPercent());
        if(dynamicBill.isPresent())return persistDynamic(dynamicBill.get());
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

    /** Preview reads never persist an estimated bill for a job that has not completed. */
    @Transactional
    public BillingRecordDto getBillForRead(Long bookingId){
        var existing=findBillByBookingId(bookingId);if(existing.isPresent())return existing.get();
        var rows=jdbcTemplate.queryForList("SELECT status::text,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot FROM bookings WHERE id=?",bookingId);
        if(rows.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking not found");
        var b=rows.getFirst();
        if(java.util.Set.of("COMPLETED","PAID","DISPUTED").contains(b.get("status").toString()))return getOrCreateBill(bookingId);
        int minutes=((BigDecimal)b.get("estimated_hours")).multiply(BigDecimal.valueOf(60)).setScale(0,RoundingMode.HALF_UP).intValueExact();
        var preview=dynamic==null?Optional.<BillingRecordDto>empty():dynamic.bill(bookingId,minutes,(BigDecimal)b.get("hourly_rate_snapshot"),(BigDecimal)b.get("minimum_hours_snapshot"),(BigDecimal)b.get("commission_percent_snapshot"));
        if(preview.isPresent())return preview.get();
        var calc=BillCalculator.calculate(minutes,(BigDecimal)b.get("hourly_rate_snapshot"),(BigDecimal)b.get("minimum_hours_snapshot"),(BigDecimal)b.get("commission_percent_snapshot"));
        return new BillingRecordDto(null,bookingId,calc.actualMinutes(),calc.billableMinutes(),calc.hourlyRate(),calc.minimumHours(),calc.subtotal(),calc.commissionPercent(),calc.commissionAmount(),calc.totalAmount(),java.time.Instant.now());
    }

    /** Reconcile only unpaid bills with persisted completed-session time; existing payment amounts are immutable. */
    @Transactional
    public BillingRecordDto finalizeTrackedBill(Long bookingId){
        lockBooking(bookingId);
        var rows=jdbcTemplate.queryForList("""
            SELECT b.status::text,b.hourly_rate_snapshot,b.minimum_hours_snapshot,b.commission_percent_snapshot,s.started_at,s.ended_at
            FROM bookings b JOIN job_sessions s ON s.booking_id=b.id WHERE b.id=?
            """,bookingId);
        if(rows.isEmpty())throw notReady();var b=rows.getFirst();
        if(!java.util.Set.of("COMPLETED","PAID","DISPUTED").contains(b.get("status").toString())||b.get("started_at")==null||b.get("ended_at")==null)throw notReady();
        var start=((java.sql.Timestamp)b.get("started_at")).toInstant();var end=((java.sql.Timestamp)b.get("ended_at")).toInstant();
        if(end.isBefore(start))throw notReady();
        int minutes=Math.toIntExact(java.time.Duration.between(start,end).toMinutes());
        var fixed=dynamic==null?Optional.<BillingRecordDto>empty():dynamic.bill(bookingId,minutes,(BigDecimal)b.get("hourly_rate_snapshot"),(BigDecimal)b.get("minimum_hours_snapshot"),(BigDecimal)b.get("commission_percent_snapshot"));
        if(fixed.isPresent()){
            var oldFixed=findBillByBookingId(bookingId);
            if(oldFixed.isPresent()){
                if(oldFixed.get().totalAmount().compareTo(fixed.get().totalAmount())==0&&oldFixed.get().commissionAmount().compareTo(fixed.get().commissionAmount())==0&&oldFixed.get().actualMinutes()==minutes)return oldFixed.get();
                throw new ApiException(HttpStatus.CONFLICT,"BILL_RECONCILIATION_REQUIRED","An existing fixed-price bill requires reconciliation");
            }
            return persistDynamic(fixed.get());
        }
        var calc=BillCalculator.calculate(minutes,(BigDecimal)b.get("hourly_rate_snapshot"),(BigDecimal)b.get("minimum_hours_snapshot"),(BigDecimal)b.get("commission_percent_snapshot"));
        var old=findBillByBookingId(bookingId);
        if(Boolean.TRUE.equals(jdbcTemplate.queryForObject("SELECT EXISTS(SELECT 1 FROM payments WHERE booking_id=?)",Boolean.class,bookingId))){
            if(old.isPresent()&&old.get().actualMinutes()==minutes&&old.get().billableMinutes()==calc.billableMinutes()
                &&old.get().totalAmount().compareTo(calc.totalAmount())==0&&old.get().commissionAmount().compareTo(calc.commissionAmount())==0)return old.get();
            throw new ApiException(HttpStatus.CONFLICT,"BILL_RECONCILIATION_REQUIRED","An existing payment prevents changing the recorded bill");
        }
        if(old.isEmpty())return getOrCreateBill(bookingId);
        jdbcTemplate.update("""
            UPDATE billing_records SET actual_minutes=?,billable_minutes=?,hourly_rate_snapshot=?,minimum_hours_snapshot=?,
            subtotal_amount=?,commission_percent_snapshot=?,commission_amount=?,total_amount=?,calculated_at=now() WHERE booking_id=?
            """,calc.actualMinutes(),calc.billableMinutes(),calc.hourlyRate(),calc.minimumHours(),calc.subtotal(),calc.commissionPercent(),calc.commissionAmount(),calc.totalAmount(),bookingId);
        return findBillByBookingId(bookingId).orElseThrow();
    }
    public String durationBasis(BillingRecordDto bill){
        if(bill.id()==null)return "ESTIMATED_PREVIEW";
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND started_at IS NOT NULL AND ended_at>=started_at AND floor(extract(epoch FROM ended_at-started_at)/60)=?)",Boolean.class,bill.bookingId(),bill.actualMinutes()))?"SERVER_JOB_SESSION":"RECORDED_LEGACY_UNVERIFIED";
    }
    private BillingRecordDto persistDynamic(BillingRecordDto bill){
        jdbcTemplate.update("INSERT INTO billing_records(booking_id,actual_minutes,billable_minutes,hourly_rate_snapshot,minimum_hours_snapshot,subtotal_amount,commission_percent_snapshot,commission_amount,total_amount,calculated_at) VALUES (?,?,?,?,?,?,?,?,?,now()) ON CONFLICT(booking_id) DO NOTHING",bill.bookingId(),bill.actualMinutes(),bill.billableMinutes(),bill.hourlyRateSnapshot(),bill.minimumHoursSnapshot(),bill.subtotalAmount(),bill.commissionPercentSnapshot(),bill.commissionAmount(),bill.totalAmount());
        return findBillByBookingId(bill.bookingId()).orElseThrow();
    }
    private void lockBooking(Long bookingId){if(jdbcTemplate.queryForList("SELECT id FROM bookings WHERE id=? FOR UPDATE",bookingId).isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking not found");}
    private ApiException notReady(){return new ApiException(HttpStatus.CONFLICT,"BILL_NOT_READY","A final bill requires authoritative completed-session timestamps");}

    private record BillingData(
            BigDecimal hourlyRate,
            BigDecimal minHours,
            BigDecimal commPercent,
            int actualMinutes
    ) {
    }
}
