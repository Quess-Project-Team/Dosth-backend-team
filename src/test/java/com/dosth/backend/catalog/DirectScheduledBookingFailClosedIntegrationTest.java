package com.dosth.backend.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
        "dynamic.booking.quote-policy-approved=true", "dynamic.booking.quote-ttl=PT5M",
        "dynamic.booking.pricing-approved=true",
        "dynamic.booking.scheduling-policy-approved=true", "dynamic.booking.scheduling-horizon=P7D",
        "dynamic.booking.confirmation-policy-approved=true",
        "helper.workflows.enabled=true", "helper.workflows.policy-approved=true",
        "helper.workflows.radius-meters=5000", "helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3", "helper.workflows.radius-expansion=2",
        "helper.workflows.offer-timeout=60s", "helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h", "helper.workflows.overtime-timeout=5m",
        "scheduled-fulfilment.enabled=false", "scheduled-fulfilment.policy-approved=false"
})
class DirectScheduledBookingFailClosedIntegrationTest extends CatalogApiTestSupport {

    @Test
    void scheduledDirectEndpointsFailClosedWhenScheduledFulfilmentDisabled() throws Exception {
        long category = category(true);
        long task = task(category, true);
        db.update("""
                INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from)
                VALUES (?,350.00,1.00,12.00,now()-interval '1 hour')
                """, category);
        long helper = AdminTestSupport.createHelperUser(db, "APPROVED");
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", helper, category);
        db.update("""
                INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from,active)
                VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,?,true)
                """, helper, Instant.now().minusSeconds(3600).atOffset(ZoneOffset.UTC));

        String custToken = customerToken();
        Instant scheduledAt = Instant.now().plusSeconds(4 * 3600L).truncatedTo(ChronoUnit.SECONDS);

        api.perform(get("/api/v1/categories/{c}/tasks/{t}/form-config", category, task)
                        .param("assignmentMode", "DIRECT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supportsInstant").value(true))
                .andExpect(jsonPath("$.supportsScheduled").value(false))
                .andExpect(jsonPath("$.scheduling").doesNotExist());

        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(category)).param("taskId", Long.toString(task))
                        .param("latitude", "20").param("longitude", "85")
                        .param("bookingMode", "SCHEDULED").param("scheduledAt", scheduledAt.toString()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SCHEDULED_FULFILMENT_NOT_ENABLED"));

        String body = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":2,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Fail Closed Rd","latitude":20,"longitude":85,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(category, task, scheduledAt, helper);
        api.perform(post("/api/v1/bookings/quote")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SCHEDULED_FULFILMENT_NOT_ENABLED"));
    }
}
