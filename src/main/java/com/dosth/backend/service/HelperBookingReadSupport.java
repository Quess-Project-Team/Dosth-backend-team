package com.dosth.backend.service;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.math.*;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only building blocks. Callers establish offer/booking ownership before invoking. */
@Service
public class HelperBookingReadSupport {
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.dosth.backend.dynamic.DynamicFinancialSnapshot dynamic;
    private final JdbcTemplate jdbc;private final PaymentProperties payment;
    public HelperBookingReadSupport(JdbcTemplate jdbc,PaymentProperties payment){this.jdbc=jdbc;this.payment=payment;}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Task(long taskId,String name,int quantity,BigDecimal estimatedHours,BigDecimal estimatedPrice){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PricePreview(String basis,String currency,int estimatedMinutes,int billableMinutes,BigDecimal hourlyRate,
            BigDecimal minimumHours,BigDecimal grossAmount,BigDecimal commission,BigDecimal gatewayFee,BigDecimal gatewayTax,BigDecimal helperNet){}
    public List<Task> tasks(long booking){return jdbc.query("""
        SELECT t.id,t.name,i.quantity,i.estimated_hours,i.estimated_price_snapshot FROM booking_items i
        JOIN tasks t ON t.id=i.task_id WHERE i.booking_id=? ORDER BY i.id
        """,(r,n)->new Task(r.getLong(1),r.getString(2),r.getInt(3),r.getBigDecimal(4),r.getBigDecimal(5)),booking);}
    public PricePreview estimate(long booking){return jdbc.queryForObject("SELECT estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot FROM bookings WHERE id=?",
        (r,n)->{
            int minutes=r.getBigDecimal(1).multiply(BigDecimal.valueOf(60)).setScale(0,RoundingMode.HALF_UP).intValueExact();
            var captured=dynamic==null?java.util.Optional.<com.dosth.backend.dto.BillingRecordDto>empty():dynamic.bill(booking,minutes,r.getBigDecimal(2),r.getBigDecimal(3),r.getBigDecimal(4));
            if(captured.isPresent()){
                var bill=captured.get();var split=dynamic.adjustSplit(booking,PaymentSplitCalculator.calculate(bill.totalAmount(),bill.commissionPercentSnapshot(),payment.getFee().getEstimatePercent(),payment.getFee().getGstPercentOnFee(),null,null));
                return new PricePreview("CAPTURED_QUOTE_NOT_POSTED",payment.getGateway().getCurrency(),minutes,bill.billableMinutes(),bill.hourlyRateSnapshot(),bill.minimumHoursSnapshot(),bill.totalAmount(),split.commission(),split.gatewayFee(),split.gatewayTax(),split.helperEarning());
            }
            var bill=BillCalculator.calculate(minutes,r.getBigDecimal(2),r.getBigDecimal(3),r.getBigDecimal(4));
            var split=bill.totalAmount().signum()==0?null:PaymentSplitCalculator.calculate(bill.totalAmount(),bill.commissionPercent(),payment.getFee().getEstimatePercent(),payment.getFee().getGstPercentOnFee(),null,null);
            return new PricePreview("ESTIMATED_NOT_POSTED",payment.getGateway().getCurrency(),minutes,bill.billableMinutes(),bill.hourlyRate(),bill.minimumHours(),bill.totalAmount(),
                split==null?BigDecimal.ZERO:split.commission(),split==null?BigDecimal.ZERO:split.gatewayFee(),split==null?BigDecimal.ZERO:split.gatewayTax(),split==null?BigDecimal.ZERO:split.helperEarning());
        },booking);}
}
