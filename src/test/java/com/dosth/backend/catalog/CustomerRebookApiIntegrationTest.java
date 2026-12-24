package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.dynamic.ServiceConfigurationManagement;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
        "dynamic.booking.quote-policy-approved=true", "dynamic.booking.quote-ttl=PT5M",
        "dynamic.booking.pricing-approved=true",
        "dynamic.booking.confirmation-policy-approved=true",
        "helper.workflows.enabled=true", "helper.workflows.policy-approved=true",
        "helper.workflows.radius-meters=5000", "helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3", "helper.workflows.radius-expansion=2",
        "helper.workflows.offer-timeout=60s", "helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h", "helper.workflows.overtime-timeout=5m",
        "spring.rabbitmq.listener.simple.auto-startup=false"
})
class CustomerRebookApiIntegrationTest extends CatalogApiTestSupport {
    @Autowired ServiceConfigurationManagement configurations;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired LocalKycDocumentStorage storage;

    private final List<Long> helpers = new ArrayList<>();
    private final List<String> documentKeys = new ArrayList<>();

    @AfterEach void cleanPresenceAndDocuments() {
        for (long helper : helpers) {
            presence.offline(helper);
        }
        for (String key : documentKeys) {
            storage.delete(key);
        }
    }

    @Test void recentHelpersKeepsOfflineAndStaleHistoryHidesOthersAndAcceptsSkewedFreshGps() throws Exception {
        long category = categoryWithRate();
        long task = publishedTask(category, true);
        long customerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        long otherCustomerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String customer = AdminTestSupport.generateToken(encoder, issuer, appAudience, customerId, "CUSTOMER");
        String otherCustomer = AdminTestSupport.generateToken(encoder, issuer, appAudience, otherCustomerId, "CUSTOMER");

        long offlineHelper = helper(category, true, null, null);
        long staleHelper = helper(category, true, 20.001, Instant.now().minusSeconds(125));
        long skewedHelper = helper(category, true, 20.001, Instant.now().plusSeconds(30));

        completedBooking(customerId, offlineHelper, category, task, "COMPLETED");
        completedBooking(customerId, staleHelper, category, task, "PAID");
        completedBooking(customerId, skewedHelper, category, task, "COMPLETED");

        var recent = api.perform(get("/api/v1/customers/me/recent-helpers")
                        .param("filter", "RECENT")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andReturn();
        var recentContent = json.readTree(recent.getResponse().getContentAsString()).path("content");
        assertThat(recentContent).hasSize(3);

        var byId = new java.util.HashMap<Long, com.fasterxml.jackson.databind.JsonNode>();
        recentContent.forEach(item -> byId.put(item.path("id").asLong(), item));

        assertThat(byId.get(offlineHelper).path("online").asBoolean()).isFalse();
        assertThat(byId.get(offlineHelper).path("bookingEligible").asBoolean()).isFalse();
        assertThat(byId.get(offlineHelper).path("eligibilityReasons").toString()).contains("OFFLINE");

        assertThat(byId.get(staleHelper).path("online").asBoolean()).isTrue();
        assertThat(byId.get(staleHelper).path("gpsFresh").asBoolean()).isFalse();
        assertThat(byId.get(staleHelper).path("bookingEligible").asBoolean()).isFalse();
        assertThat(byId.get(staleHelper).path("eligibilityReasons").toString()).contains("LOCATION_STALE");

        assertThat(byId.get(skewedHelper).path("online").asBoolean()).isTrue();
        assertThat(byId.get(skewedHelper).path("gpsFresh").asBoolean()).isTrue();
        assertThat(byId.get(skewedHelper).path("bookingEligible").asBoolean()).isTrue();
        assertThat(byId.get(skewedHelper).path("eligibleCategories")).hasSize(1);

        api.perform(get("/api/v1/customers/me/recent-helpers")
                        .param("filter", "AVAILABLE_NOW")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(skewedHelper));

        api.perform(get("/api/v1/customers/me/recent-helpers")
                        .header("Authorization", "Bearer " + otherCustomer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.content").isEmpty());
    }

    @Test void rebookEligibilityReturnsOfferedServicesForEligibleHelper() throws Exception {
        long catPublished = categoryWithRate();
        long publishedTask = publishedTask(catPublished, true);
        long catFallback = categoryWithRate();
        long fallbackTask = task(catFallback, true);
        long customerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String customer = AdminTestSupport.generateToken(encoder, issuer, appAudience, customerId, "CUSTOMER");

        long helperId = helper(catPublished, true, 20.001, Instant.now().minusSeconds(5));
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", helperId, catFallback);
        completedBooking(customerId, helperId, catPublished, publishedTask, "PAID");

        api.perform(get("/api/v1/customers/me/helpers/{helperId}/rebook-eligibility", helperId)
                        .param("latitude", "20")
                        .param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.helper.id").value(helperId))
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.reasons").isEmpty())
                .andExpect(jsonPath("$.offeredCategories.length()").value(2))
                .andExpect(jsonPath("$.offeredCategories[0].categoryId").value(catPublished))
                .andExpect(jsonPath("$.offeredCategories[0].tasks[0].taskId").value(publishedTask))
                .andExpect(jsonPath("$.offeredCategories[1].categoryId").value(catFallback))
                .andExpect(jsonPath("$.offeredCategories[1].tasks[0].taskId").value(fallbackTask))
                .andExpect(jsonPath("$.lastCompletedService.categoryId").value(catPublished))
                .andExpect(jsonPath("$.lastCompletedService.taskIds[0]").value(publishedTask));
    }

    @Test void rebookEligibilityReportsSpecificReasonCodes() throws Exception {
        long category = categoryWithRate();
        long task = publishedTask(category, true);
        long customerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String customer = AdminTestSupport.generateToken(encoder, issuer, appAudience, customerId, "CUSTOMER");

        // 1. OFFLINE
        long offline = helper(category, true, null, null);
        completedBooking(customerId, offline, category, task, "COMPLETED");
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", offline)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("OFFLINE"));

        // 2. LOCATION_STALE
        long stale = helper(category, true, 20.001, Instant.now().minusSeconds(125));
        completedBooking(customerId, stale, category, task, "COMPLETED");
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", stale)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("LOCATION_STALE"));

        // 3. OUT_OF_COVERAGE
        long far = helper(category, true, 21.0, Instant.now().minusSeconds(5));
        completedBooking(customerId, far, category, task, "COMPLETED");
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", far)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("OUT_OF_COVERAGE"));

        // 4. BUSY
        long busy = helper(category, true, 20.001, Instant.now().minusSeconds(5));
        completedBooking(customerId, busy, category, task, "COMPLETED");
        long otherCustomer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        db.update("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,
                    service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?,?,'%d'::bigint,'INSTANT','ASSIGNED','Active job',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300,now())
                """.formatted(category), otherCustomer, busy);
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", busy)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("BUSY"));

        // 5. NO_ELIGIBLE_TASKS (helper removed from categories after completing past job)
        long noTasks = helper(category, true, 20.001, Instant.now().minusSeconds(5));
        completedBooking(customerId, noTasks, category, task, "COMPLETED");
        db.update("DELETE FROM helper_categories WHERE helper_id=?", noTasks);
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", noTasks)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.offeredCategories").isEmpty())
                .andExpect(jsonPath("$.reasons[0]").value("NO_ELIGIBLE_TASKS"));

        // 6. KYC / approval failure
        long unapproved = helper(category, false, 20.001, Instant.now().minusSeconds(5));
        completedBooking(customerId, unapproved, category, task, "COMPLETED");
        var kycRes = api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", unapproved)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andReturn();
        assertThat(kycRes.getResponse().getContentAsString())
                .contains("KYC_NOT_APPROVED")
                .contains("DOCUMENTS_NOT_APPROVED_OR_UNAVAILABLE");
    }

    @Test void rebookEligibilityEnforcesOwnershipValidationAndCustomerSecurity() throws Exception {
        long category = categoryWithRate();
        long task = publishedTask(category, true);
        long customerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        long otherCustomerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        long helperId = helper(category, true, 20.001, Instant.now().minusSeconds(5));
        completedBooking(otherCustomerId, helperId, category, task, "COMPLETED");

        String customer = AdminTestSupport.generateToken(encoder, issuer, appAudience, customerId, "CUSTOMER");
        String helperToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, helperId, "HELPER");

        // Never completed a booking with this helper -> 404
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", helperId)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REBOOK_HELPER_NOT_FOUND"));

        // Invalid coordinates -> 400 VALIDATION_ERROR
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", helperId)
                        .param("latitude", "91").param("longitude", "181")
                        .header("Authorization", "Bearer " + customer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));

        // Security: HELPER & ADMIN rejected (403), unauthenticated rejected (401)
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", helperId)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isForbidden());
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", helperId)
                        .param("latitude", "20").param("longitude", "85")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        api.perform(get("/api/v1/customers/me/helpers/{id}/rebook-eligibility", helperId)
                        .param("latitude", "20").param("longitude", "85"))
                .andExpect(status().isUnauthorized());
    }

    private long categoryWithRate() {
        long category = category(true);
        db.update("""
                INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from)
                VALUES (?,300,1,10,now() - interval '1 hour')
                """, category);
        return category;
    }

    private long publishedTask(long category, boolean supportsInstant) throws Exception {
        long task = task(category, true);
        configurations.draft(admin, category, task, new ServiceConfigurationManagement.Draft(
                "HOURLY", json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),
                supportsInstant, !supportsInstant, null, null, 0));
        long revision = db.queryForObject("""
                SELECT r.id FROM service_configuration_revisions r
                JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?
                """, Long.class, task);
        configurations.publish(admin, category, task, revision, 1);
        return task;
    }

    private long helper(long category, boolean approvedKyc, Double latitude, Instant capturedAt) throws Exception {
        long id = AdminTestSupport.createHelperUser(db, "APPROVED");
        helpers.add(id);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", id, category);
        if (approvedKyc) {
            db.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')", id);
            var output = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", output);
            byte[] bytes = output.toByteArray();
            for (KycDocumentType type : KycDocumentType.values()) {
                String key = storage.newKey(id, type, "png");
                storage.write(key, bytes);
                documentKeys.add(key);
                db.update("""
                        INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,
                            media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                        VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                        """, id, type.name(), key, bytes.length, KycUploadValidator.hash(bytes));
            }
        }
        if (latitude != null) {
            Instant now = Instant.now();
            presence.online(id, now);
            presence.location(id, new LocationRequest(latitude, 85d, 5d, capturedAt), now);
        }
        return id;
    }

    private void completedBooking(long customerId, long helperId, long categoryId, long taskId, String status) {
        long bookingId = db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,
                    service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?,?,?,'INSTANT',?::booking_status,'Past job address',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300,now() - interval '2 hours')
                RETURNING id
                """, Long.class, customerId, helperId, categoryId, status);
        db.update("""
                INSERT INTO booking_items(booking_id,task_id,quantity,estimated_hours,estimated_price_snapshot)
                VALUES (?,?,1,1,300)
                """, bookingId, taskId);
        db.update("""
                INSERT INTO job_sessions(booking_id,started_at,ended_at)
                VALUES (?,now() - interval '90 minutes',now() - interval '30 minutes')
                """, bookingId);
    }
}
