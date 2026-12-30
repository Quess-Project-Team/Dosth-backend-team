package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.dynamic.BookingConfirmationService;
import com.dosth.backend.dynamic.BookingQuoteService;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties={
        "dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M",
        "dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true",
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class PreviousHelperDirectBookingRegressionIntegrationTest extends CatalogApiTestSupport {
    @Autowired BookingQuoteService quotes;
    @Autowired BookingConfirmationService confirmations;
    @Autowired HelperDispatchService dispatch;
    @MockitoBean HelperEligibilityService eligibility;
    @MockitoBean HelperMobilePresenceStore presence;

    @Test void previousHelperStillSupportsTheExistingInstantDirectBookingPathWithSsfeEnabled() throws Exception {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        long category=category(true),task=task(category,true);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,category);
        db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,300,1,10,now()-interval '1 day')",category);
        long previous=db.queryForObject("INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at) VALUES (?,?,?,'INSTANT','COMPLETED','Previous helper booking',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300,now()-interval '2 hours') RETURNING id",Long.class,customer,helper,category);
        db.update("INSERT INTO booking_items(booking_id,task_id,quantity,estimated_hours,estimated_price_snapshot) VALUES (?,?,1,1,300)",previous,task);
        db.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '90 minutes',now()-interval '30 minutes')",previous);
        when(eligibility.check(helper)).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        when(presence.read(eq(helper),any(Instant.class))).thenAnswer(call->{
            Instant now=call.getArgument(1);var location=new Location(20,85,5,now.minusSeconds(5),now.minusSeconds(5),now.plusSeconds(120));
            return new HelperMobilePresenceStore.Presence(true,now.plusSeconds(120),location);
        });
        long customerId=customer;String token=AdminTestSupport.generateToken(encoder,issuer,appAudience,customerId,"CUSTOMER");
        api.perform(get("/api/v1/customers/me/helpers/{helperId}/rebook-eligibility",helper)
                        .param("latitude","20").param("longitude","85").header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.lastCompletedService.categoryId").value(category));

        var draft=json.readTree("{\"categoryId\":"+category+",\"taskId\":"+task+",\"schemaVersion\":1,\"durationHours\":1,\"fieldValues\":{}}");
        var quote=quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Previous helper direct address",
                new BigDecimal("20"),new BigDecimal("85"),null,null,"DIRECT",helper));
        var receipt=confirmations.confirm(customer,new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()),"previous-helper-direct"));
        var booking=db.queryForMap("SELECT booking_type::text,assignment_mode,selected_helper_id,helper_id,status::text FROM bookings WHERE id=?",receipt.bookingId());
        assertThat(booking.get("booking_type")).isEqualTo("INSTANT");
        assertThat(booking.get("assignment_mode")).isEqualTo("DIRECT");
        assertThat(((Number)booking.get("selected_helper_id")).longValue()).isEqualTo(helper);
        assertThat(booking.get("helper_id")).isNull();
        assertThat(booking.get("status")).isEqualTo("SEARCHING");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",Integer.class,receipt.bookingId())).isGreaterThanOrEqualTo(1);
    }

    @Test void directQuoteRejectsAServiceDurationThatEntersTheProtectedWindow() throws Exception {
        Fixture f=fixture();
        addScheduledCommitment(f.customer(),f.helper(),f.category(),Instant.now().plusSeconds(2*60*60));
        String customerToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,f.customer(),"CUSTOMER");
        api.perform(get("/api/v1/customers/me/helpers/{helperId}/rebook-eligibility",f.helper())
                        .param("latitude","20").param("longitude","85").header("Authorization","Bearer "+customerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eligible").value(true));

        assertThatThrownBy(()->quotes.create(f.customer(),request(f,1.5)))
                .isInstanceOf(com.dosth.backend.common.exception.ApiException.class)
                .extracting("code").isEqualTo("HELPER_UNAVAILABLE");
    }

    @Test void directConfirmationAndFinalAcceptanceRecheckACommitmentAddedAfterDiscovery() throws Exception {
        Fixture confirmation=fixture();
        var confirmationQuote=quotes.create(confirmation.customer(),request(confirmation,1.5));
        addScheduledCommitment(confirmation.customer(),confirmation.helper(),confirmation.category(),Instant.now().plusSeconds(2*60*60));

        assertThatThrownBy(()->confirmations.confirm(confirmation.customer(),
                new BookingConfirmationService.Request(UUID.fromString(confirmationQuote.quoteId()),"scheduled-protection-confirm")))
                .isInstanceOf(com.dosth.backend.common.exception.ApiException.class)
                .extracting("code").isEqualTo("HELPER_UNAVAILABLE");
        assertThat(db.queryForObject("SELECT count(*) FROM bookings WHERE customer_id=? AND assignment_mode='DIRECT'",Integer.class,confirmation.customer())).isZero();

        Fixture acceptance=fixture();
        var acceptanceQuote=quotes.create(acceptance.customer(),request(acceptance,1.5));
        var receipt=confirmations.confirm(acceptance.customer(),
                new BookingConfirmationService.Request(UUID.fromString(acceptanceQuote.quoteId()),"scheduled-protection-accept"));
        dispatch.dispatch(receipt.bookingId());
        addScheduledCommitment(acceptance.customer(),acceptance.helper(),acceptance.category(),Instant.now().plusSeconds(2*60*60));
        assertThatThrownBy(()->dispatch.accept(new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic").header("alg","HS256")
                        .subject(Long.toString(acceptance.helper())).issuer(issuer).audience(List.of(appAudience))
                        .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600)).claim("token_type","access")
                        .claim("roles",List.of("HELPER")).build(),List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_HELPER"))),
                receipt.bookingId()))
                .isInstanceOf(com.dosth.backend.common.exception.ApiException.class)
                .extracting("code").isEqualTo("HELPER_UNAVAILABLE");
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,receipt.bookingId())).isEqualTo("SEARCHING");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,receipt.bookingId())).isZero();
    }

    private record Fixture(long customer,long helper,long category,long task) {}

    private Fixture fixture() throws Exception {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        long category=category(true),task=task(category,true);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,category);
        db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,300,1,10,now()-interval '1 day')",category);
        long previous=db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?,?,?,'INSTANT','COMPLETED','Previous helper booking',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300,now()-interval '2 hours') RETURNING id
                """,Long.class,customer,helper,category);
        db.update("INSERT INTO booking_items(booking_id,task_id,quantity,estimated_hours,estimated_price_snapshot) VALUES (?,?,1,1,300)",previous,task);
        db.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '90 minutes',now()-interval '30 minutes')",previous);
        when(eligibility.check(helper)).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        when(presence.read(eq(helper),any(Instant.class))).thenAnswer(call->{
            Instant now=call.getArgument(1);var location=new Location(20,85,5,now.minusSeconds(5),now.minusSeconds(5),now.plusSeconds(120));
            return new HelperMobilePresenceStore.Presence(true,now.plusSeconds(120),location);
        });
        return new Fixture(customer,helper,category,task);
    }

    private BookingQuoteService.Request request(Fixture fixture,double hours) throws Exception {
        var draft=json.readTree("{\"categoryId\":"+fixture.category()+",\"taskId\":"+fixture.task()+
                ",\"schemaVersion\":1,\"durationHours\":"+hours+",\"fieldValues\":{}}");
        return new BookingQuoteService.Request(draft,"INSTANT","Scheduled protection address",
                new BigDecimal("20"),new BigDecimal("85"),null,null,"DIRECT",fixture.helper());
    }

    private void addScheduledCommitment(long customer,long helper,long category,Instant start) {
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        long booking=db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    assigned_at,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Protected future service',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,?,1,300,1,10,300) RETURNING id
                """,Long.class,customer,helper,category,now.atOffset(java.time.ZoneOffset.UTC),start.atOffset(java.time.ZoneOffset.UTC));
        db.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation) VALUES (?,?,?,?,0)",
                booking,helper,start.atOffset(java.time.ZoneOffset.UTC),start.plusSeconds(75*60).atOffset(java.time.ZoneOffset.UTC));
        db.update("""
                INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,
                    reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at)
                VALUES (?,0,?,?,?,?,?,?)
                """,booking,helper,start.atOffset(java.time.ZoneOffset.UTC),start.minusSeconds(3600).atOffset(java.time.ZoneOffset.UTC),
                start.minusSeconds(3600).atOffset(java.time.ZoneOffset.UTC),start.minusSeconds(2700).atOffset(java.time.ZoneOffset.UTC),
                start.minusSeconds(1800).atOffset(java.time.ZoneOffset.UTC));
    }
}
