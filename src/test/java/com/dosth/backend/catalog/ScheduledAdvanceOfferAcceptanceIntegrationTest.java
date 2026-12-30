package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.ScheduledAdvanceDiscoveryService;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class ScheduledAdvanceOfferAcceptanceIntegrationTest extends CatalogApiTestSupport {
    @Autowired ScheduledAdvanceDiscoveryService discovery;
    @MockitoBean HelperEligibilityService eligibility;
    @MockitoBean HelperMobilePresenceStore presence;

    @Test void futureOfferCanBeDiscoveredAndAcceptedWithoutCurrentGps() throws Exception {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        long category=category(true);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,category);
        db.update("INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,now()-interval '1 day')",helper);
        Instant scheduledAt=Instant.now().plusSeconds(3*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        long booking=db.queryForObject("""
                INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,scheduled_at,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,'SCHEDULED','SEARCHING','Future service',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,
                    1,300,1,10,300) RETURNING id
                """,Long.class,customer,category,scheduledAt.atOffset(java.time.ZoneOffset.UTC));
        when(eligibility.check(helper)).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        doAnswer(call->call.<java.util.Collection<Long>>getArgument(0).stream().collect(Collectors.toMap(
                id->id,id->new HelperEligibilityService.Eligibility(true,List.of()))))
                .when(eligibility).checkAll(anyCollection());

        discovery.discover(booking);
        String token=AdminTestSupport.generateToken(encoder,issuer,appAudience,helper,"HELPER");
        api.perform(get("/api/v1/helpers/me/job-requests").header("Authorization","Bearer "+token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].booking_id").value(booking))
                .andExpect(jsonPath("$.content[0].future_commitment_required").value(true));

        api.perform(post("/api/v1/bookings/{id}/accept",booking).header("Authorization","Bearer "+token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(booking))
                .andExpect(jsonPath("$.status").value("ASSIGNED"));

        assertThat(db.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",String.class,booking,helper)).isEqualTo("ACCEPTED");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND helper_id=? AND released_at IS NULL",Integer.class,booking,helper)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",String.class,booking)).isEqualTo("CONVERTED");
        assertThat(db.queryForObject("SELECT count(*) FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",Integer.class,booking)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT expires_at<=? FROM helper_job_offers WHERE booking_id=? AND helper_id=?",Boolean.class,scheduledAt.atOffset(java.time.ZoneOffset.UTC),booking,helper)).isTrue();
        verifyNoInteractions(presence);
    }
}
