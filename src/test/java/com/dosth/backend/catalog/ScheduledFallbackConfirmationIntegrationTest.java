package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dynamic.BookingConfirmationService;
import com.dosth.backend.dynamic.BookingQuoteService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties={
        "dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M",
        "dynamic.booking.pricing-approved=true","dynamic.booking.scheduling-policy-approved=true",
        "dynamic.booking.scheduling-horizon=P7D",
        "dynamic.booking.confirmation-policy-approved=true"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class ScheduledFallbackConfirmationIntegrationTest extends CatalogApiTestSupport {
    @Autowired BookingQuoteService quotes;
    @Autowired BookingConfirmationService confirmations;

    @Test void scheduledHourlyFallbackConfirmsTheQuotedScheduleAndRateSnapshot() throws Exception {
        long category=category(true),task=task(category,true);
        db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,350,1.5,12,now()-interval '1 minute')",category);
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        Instant scheduledAt=Instant.now().plusSeconds(2*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var draft=json.readTree("{\"categoryId\":"+category+",\"taskId\":"+task+",\"schemaVersion\":1,\"durationHours\":2,\"fieldValues\":{}}");
        var quote=quotes.create(customer,new BookingQuoteService.Request(draft,"SCHEDULED","Scheduled fallback address",
                new BigDecimal("20"),new BigDecimal("85"),scheduledAt,null));

        var receipt=confirmations.confirm(customer,new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()),"scheduled-fallback"));
        var booking=db.queryForMap("SELECT booking_type::text,scheduled_at,estimated_hours,hourly_rate_snapshot,estimate_amount FROM bookings WHERE id=?",receipt.bookingId());
        assertThat(booking.get("booking_type")).isEqualTo("SCHEDULED");
        assertThat(((java.sql.Timestamp)booking.get("scheduled_at")).toInstant()).isEqualTo(scheduledAt);
        assertThat((BigDecimal)booking.get("estimated_hours")).isEqualByComparingTo("2");
        assertThat((BigDecimal)booking.get("hourly_rate_snapshot")).isEqualByComparingTo("350");
        assertThat((BigDecimal)booking.get("estimate_amount")).isEqualByComparingTo("716.52");
        assertThat(db.queryForObject("SELECT pricing_source FROM dynamic_booking_quotes WHERE id=?",String.class,UUID.fromString(quote.quoteId())))
                .isEqualTo("CATEGORY_RATE_FALLBACK");
        assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,UUID.fromString(quote.quoteId())))
                .isEqualTo("CONSUMED");
    }
}
