package com.dosth.backend.catalog;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.dynamic.BookingConfirmationService;
import com.dosth.backend.dynamic.BookingQuoteService;
import com.dosth.backend.dynamic.ServiceConfigurationManagement;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.TestPropertySource;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
class CustomerEligibleHelpersIntegrationTest extends CatalogApiTestSupport {
    @Autowired ServiceConfigurationManagement configurations;
    @Autowired BookingQuoteService quotes;
    @Autowired BookingConfirmationService confirmations;
    @Autowired HelperDispatchService dispatch;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired LocalKycDocumentStorage storage;

    private final List<Long> helpers = new ArrayList<>();
    private final List<String> documentKeys = new ArrayList<>();

    @AfterEach void cleanPresenceAndDocuments() {
        for (long helper : helpers) presence.offline(helper);
        for (String key : documentKeys) storage.delete(key);
    }

    private long publishedTask(long category) throws Exception {
        return publishedTask(category, true);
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

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(
            String token, long category, long task, int page, int size) {
        var request = get("/api/v1/customers/me/eligible-helpers")
                .param("categoryId", Long.toString(category)).param("taskId", Long.toString(task))
                .param("latitude", "20").param("longitude", "85")
                .param("page", Integer.toString(page)).param("size", Integer.toString(size));
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private JwtAuthenticationToken helperAuthentication(long helper) {
        return new JwtAuthenticationToken(Jwt.withTokenValue("isolated-test")
                .header("alg", "HS256").subject(Long.toString(helper))
                .expiresAt(Instant.now().plusSeconds(600)).build(),
                List.of(new SimpleGrantedAuthority("ROLE_HELPER")));
    }

    private BookingQuoteService.Request quoteRequest(long category, long task, String assignment, Long selected)
            throws Exception {
        return new BookingQuoteService.Request(json.readTree("{\"categoryId\":" + category +
                ",\"taskId\":" + task + ",\"schemaVersion\":1,\"durationHours\":1.5,\"fieldValues\":{}}"),
                "INSTANT", "Isolated service address", new BigDecimal("20"), new BigDecimal("85"),
                null, null, assignment, selected);
    }

    @Test void findsNewHelpersForMultipleServicesInExactDistanceOrderWithPagination() throws Exception {
        long firstCategory = category(true), firstTask = publishedTask(firstCategory);
        long secondCategory = category(true), secondTask = publishedTask(secondCategory);
        Instant now = Instant.now().minusSeconds(1);
        long farther = helper(firstCategory, true, 20.002, now);
        long nearer = helper(firstCategory, true, 20.001, now);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", nearer, secondCategory);
        String customer = customerToken();
        assertThat(db.queryForObject("SELECT count(*) FROM bookings WHERE helper_id IN (?,?)", Long.class,
                farther, nearer)).isZero();

        var first = api.perform(request(customer, firstCategory, firstTask, 0, 1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2)).andReturn();
        var second = api.perform(request(customer, firstCategory, firstTask, 1, 1))
                .andExpect(status().isOk()).andReturn();
        assertThat(json.readTree(first.getResponse().getContentAsString()).path("content").get(0).path("helperId").asLong())
                .isEqualTo(nearer);
        assertThat(json.readTree(second.getResponse().getContentAsString()).path("content").get(0).path("helperId").asLong())
                .isEqualTo(farther);
        api.perform(request(customer, secondCategory, secondTask, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].helperId").value(nearer))
                .andExpect(jsonPath("$.content[0].directBookingEligible").value(true));
    }

    @Test void excludesOfflineStaleOutOfRangeBusyAndUnapprovedKyc() throws Exception {
        long category = category(true), task = publishedTask(category);
        Instant fresh = Instant.now().minusSeconds(1);
        helper(category, true, null, fresh);
        helper(category, true, 20.001, Instant.now().minusSeconds(125));
        helper(category, true, 21d, fresh);
        helper(category, false, 20.001, fresh);
        long busy = helper(category, true, 20.001, fresh);
        long customerId = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        db.update("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,
                    service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?,? ,?,'INSTANT','ASSIGNED','Synthetic busy booking',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300,now())
                """, customerId, busy, category);
        String customer = AdminTestSupport.generateToken(encoder, issuer, appAudience, customerId, "CUSTOMER");
        api.perform(request(customer, category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test void rejectsWrongTaskCategoryAndAllowsAnUnpublishedService() throws Exception {
        long category = category(true), task = publishedTask(category);
        long otherCategory = category(true), unpublishedTask = task(otherCategory, true);
        String customer = customerToken();
        api.perform(request(customer, category, unpublishedTask, 0, 20))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TASK_SELECTION"));
        api.perform(request(customer, otherCategory, unpublishedTask, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        api.perform(request(customer, category, task, 333, 30))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        api.perform(request(customer, category, task, 334, 30))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
    }

    @Test void returnsEligibleHelperWithoutPublishedConfigurationButDirectQuoteStillRequiresIt() throws Exception {
        long category = category(true), task = task(category, true);
        long available = helper(category, true, 20.001, Instant.now().minusSeconds(1));
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String token = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");

        api.perform(request(token, category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].helperId").value(available))
                .andExpect(jsonPath("$.content[0].availableNow").value(true))
                .andExpect(jsonPath("$.content[0].directBookingEligible").value(false));
        assertThatThrownBy(() -> quotes.create(customer, quoteRequest(category, task, "DIRECT", available)))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("SERVICE_CONFIGURATION_NOT_FOUND"));
    }

    @Test void directBookingWithoutPublishedConfigWorksWithCategoryRateFallbackAndIsExclusive() throws Exception {
        long category = category(true), task = task(category, true);
        db.update("""
                INSERT INTO category_rates(category_id, hourly_rate, minimum_hours, commission_percent, effective_from)
                VALUES (?, 350.00, 1.00, 10.00, now() - interval '1 hour')
                """, category);
        Instant locationTime = Instant.now().minusSeconds(1);
        long selected = helper(category, true, 20.001, locationTime);
        long other = helper(category, true, 20.002, locationTime);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String token = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");

        api.perform(request(token, category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].helperId").value(selected))
                .andExpect(jsonPath("$.content[0].availableNow").value(true))
                .andExpect(jsonPath("$.content[0].directBookingEligible").value(true));

        var quote = quotes.create(customer, quoteRequest(category, task, "DIRECT", selected));
        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.selectedHelperId()).isEqualTo(selected);
        assertThat(quote.pricingModel()).isEqualTo("HOURLY");
        var quoteRow = db.queryForMap(
                "SELECT pricing_source, configuration_id, revision_id FROM dynamic_booking_quotes WHERE id=?",
                UUID.fromString(quote.quoteId()));
        assertThat(quoteRow.get("pricing_source")).isEqualTo("CATEGORY_RATE_FALLBACK");
        assertThat(quoteRow.get("configuration_id")).isNull();
        assertThat(quoteRow.get("revision_id")).isNull();

        var receipt = confirmations.confirm(customer,
                new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()), UUID.randomUUID().toString()));
        assertThat(receipt.assignmentMode()).isEqualTo("DIRECT");
        assertThat(receipt.selectedHelperId()).isEqualTo(selected);

        dispatch.dispatch(receipt.bookingId());
        assertThat(db.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",
                Long.class, receipt.bookingId())).containsExactly(selected);
        assertThatThrownBy(() -> dispatch.accept(helperAuthentication(other), receipt.bookingId()))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("JOB_OFFER_NOT_FOUND"));
        dispatch.reject(helperAuthentication(selected), receipt.bookingId());
        dispatch.timeout(receipt.bookingId());
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class,
                receipt.bookingId())).isEqualTo("NO_HELPER");
        assertThat(db.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",
                Long.class, receipt.bookingId())).containsExactly(selected);
    }

    @Test void fallbackQuoteBecomesStaleWhenAdminPublishesConfiguration() throws Exception {
        long category = category(true), task = task(category, true);
        db.update("""
                INSERT INTO category_rates(category_id, hourly_rate, minimum_hours, commission_percent, effective_from)
                VALUES (?, 300.00, 1.00, 10.00, now() - interval '1 hour')
                """, category);
        long selected = helper(category, true, 20.001, Instant.now().minusSeconds(1));
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        var quote = quotes.create(customer, quoteRequest(category, task, "DIRECT", selected));
        configurations.draft(admin, category, task, new ServiceConfigurationManagement.Draft(
                "HOURLY", json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),
                true, false, null, null, 0));
        long revision = db.queryForObject("""
                SELECT r.id FROM service_configuration_revisions r
                JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?
                """, Long.class, task);
        configurations.publish(admin, category, task, revision, 1);

        assertThatThrownBy(() -> quotes.read(customer, UUID.fromString(quote.quoteId())))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("QUOTE_STALE"));
    }

    @Test void helperScopedCategoryTasksSupportFallbackPricingAndRespectInstantRestrictions() throws Exception {
        long category = category(true), fallbackTask = task(category, true), restrictedTask = publishedTask(category, false);
        db.update("""
                INSERT INTO category_rates(category_id, hourly_rate, minimum_hours, commission_percent, effective_from)
                VALUES (?, 250.00, 1.00, 10.00, now() - interval '1 hour')
                """, category);
        long approvedHelper = helper(category, true, 20.001, Instant.now().minusSeconds(1));
        long unapprovedHelper = helper(category, false, 20.001, Instant.now().minusSeconds(1));
        String customer = customerToken();

        api.perform(get("/api/v1/categories/{id}/tasks", category)
                .param("helperId", Long.toString(approvedHelper))
                .header("Authorization", "Bearer " + customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(fallbackTask));

        api.perform(get("/api/v1/categories/{id}/tasks", category)
                .param("helperId", Long.toString(unapprovedHelper))
                .header("Authorization", "Bearer " + customer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
    }

    @Test void scheduledOnlyConfigurationDoesNotHideAvailableHelpers() throws Exception {
        long category = category(true), task = publishedTask(category, false);
        long available = helper(category, true, 20.001, Instant.now().minusSeconds(1));

        api.perform(request(customerToken(), category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].helperId").value(available))
                .andExpect(jsonPath("$.content[0].availableNow").value(true))
                .andExpect(jsonPath("$.content[0].directBookingEligible").value(false));
    }

    @Test void requiresCustomerRoleAndAuthentication() throws Exception {
        long category = category(true), task = publishedTask(category);
        api.perform(request(null, category, task, 0, 20)).andExpect(status().isUnauthorized());
        long helper = AdminTestSupport.createHelperUser(db, "APPROVED");
        String helperToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, helper, "HELPER");
        api.perform(request(helperToken, category, task, 0, 20))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test void discoveredHelperCanBeQuotedAndConfirmedForExclusiveDispatchWithoutFallback() throws Exception {
        long category = category(true), task = publishedTask(category);
        Instant locationTime = Instant.now().minusSeconds(1);
        long selected = helper(category, true, 20.001, locationTime);
        long other = helper(category, true, 20.002, locationTime);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String customerToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");
        api.perform(request(customerToken, category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].helperId").value(selected));

        var quote = quotes.create(customer, quoteRequest(category, task, "DIRECT", selected));
        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.selectedHelperId()).isEqualTo(selected);
        var receipt = confirmations.confirm(customer,
                new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()), UUID.randomUUID().toString()));
        assertThat(receipt.assignmentMode()).isEqualTo("DIRECT");
        assertThat(receipt.selectedHelperId()).isEqualTo(selected);
        var stored = db.queryForMap("SELECT assignment_mode,selected_helper_id,helper_id FROM bookings WHERE id=?",
                receipt.bookingId());
        assertThat(stored.get("assignment_mode")).isEqualTo("DIRECT");
        assertThat(((Number) stored.get("selected_helper_id")).longValue()).isEqualTo(selected);
        assertThat(stored.get("helper_id")).isNull();

        dispatch.dispatch(receipt.bookingId());
        assertThat(db.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",
                Long.class, receipt.bookingId())).containsExactly(selected);
        assertThatThrownBy(() -> dispatch.accept(helperAuthentication(other), receipt.bookingId()))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("JOB_OFFER_NOT_FOUND"));
        dispatch.reject(helperAuthentication(selected), receipt.bookingId());
        dispatch.timeout(receipt.bookingId());
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class,
                receipt.bookingId())).isEqualTo("NO_HELPER");
        assertThat(db.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",
                Long.class, receipt.bookingId())).containsExactly(selected);
    }

    @Test void quoteRechecksDurationBeyondTheDiscoveryAvailabilitySnapshot() throws Exception {
        long category = category(true), task = publishedTask(category);
        long selected = helper(category, true, 20.001, Instant.now().minusSeconds(1));
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        Instant start = Instant.now().plusSeconds(1800), end = start.plusSeconds(3600);
        long existing = db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,
                    service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,
                    minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?, ?, ?,'SCHEDULED','ASSIGNED','Future reservation',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300,now()) RETURNING id
                """, Long.class, customer, selected, category, start.atOffset(java.time.ZoneOffset.UTC));
        db.update("""
                INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end)
                VALUES (?,?,?,?)
                """, existing, selected, start.atOffset(java.time.ZoneOffset.UTC),
                end.atOffset(java.time.ZoneOffset.UTC));
        String token = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");
        api.perform(request(token, category, task, 0, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].helperId").value(selected));
        assertThatThrownBy(() -> quotes.create(customer, quoteRequest(category, task, "DIRECT", selected)))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("HELPER_UNAVAILABLE"));
    }
}
