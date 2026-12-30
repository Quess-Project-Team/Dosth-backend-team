package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.CustomerMobileDtos.BookingCancellationRequest;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingCreateRequest;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.dynamic.BookingConfirmationService;
import com.dosth.backend.dynamic.BookingQuoteService;
import com.dosth.backend.dynamic.ServiceConfigurationManagement;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.CustomerBookingService;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperFanoutService;
import com.dosth.backend.service.HelperJobService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperOutboxWorker;
import com.dosth.backend.service.ScheduledAdvanceDiscoveryService;
import com.dosth.backend.service.ScheduledReadinessService;
import com.dosth.backend.service.ScheduledReconfirmationService;
import com.dosth.backend.service.ScheduledReplacementService;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = {
        "dynamic.booking.quote-policy-approved=true", "dynamic.booking.quote-ttl=PT5M",
        "dynamic.booking.pricing-approved=true",
        "dynamic.booking.scheduling-policy-approved=true", "dynamic.booking.scheduling-horizon=P7D",
        "dynamic.booking.confirmation-policy-approved=true",
        "helper.workflows.enabled=true", "helper.workflows.policy-approved=true",
        "helper.workflows.automatic-dispatch=true",
        "helper.workflows.fanout.enabled=true",
        "helper.workflows.radius-meters=5000", "helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3", "helper.workflows.radius-expansion=2",
        "helper.workflows.offer-timeout=60s", "helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h", "helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true", "spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true", "scheduled-fulfilment.policy-approved=true",
        "scheduled-fulfilment.minimum-advance-time=PT1H",
        "scheduled-fulfilment.scheduling-horizon=P7D",
        "scheduled-fulfilment.offer-expiration=PT10M"
})
class DirectScheduledBookingIntegrationTest extends CatalogApiTestSupport {
    @Autowired ServiceConfigurationManagement configurations;
    @Autowired BookingQuoteService quotes;
    @Autowired BookingConfirmationService confirmations;
    @Autowired HelperDispatchService dispatch;
    @Autowired HelperFanoutService fanout;
    @Autowired HelperJobService helperJobs;
    @Autowired ScheduledReconfirmationService reconfirmation;
    @Autowired ScheduledReplacementService replacement;
    @Autowired ScheduledAdvanceDiscoveryService scheduledDiscovery;
    @Autowired ScheduledReadinessService readiness;
    @Autowired HelperOutboxWorker outboxWorker;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired CustomerBookingService customerBookings;
    @Autowired LocalKycDocumentStorage storage;
    @Autowired PlatformTransactionManager txManager;
    @Autowired ScheduledFulfilmentProperties scheduledPolicy;

    private final List<Long> createdHelpers = new ArrayList<>();
    private final List<String> documentKeys = new ArrayList<>();

    @AfterEach
    void cleanupDocsAndPresence() {
        for (long h : createdHelpers) {
            presence.offline(h);
        }
        createdHelpers.clear();
        for (String key : documentKeys) {
            storage.delete(key);
        }
        documentKeys.clear();
    }

    private long createHelper(long category, boolean approvedKyc, double areaLat, double areaLon,
            int radiusMeters, Instant validFrom, Instant validUntil) throws Exception {
        long helper = AdminTestSupport.createHelperUser(db, "APPROVED");
        createdHelpers.add(helper);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", helper, category);
        if (approvedKyc) {
            db.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')", helper);
            var out = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", out);
            byte[] bytes = out.toByteArray();
            for (KycDocumentType type : KycDocumentType.values()) {
                String key = storage.newKey(helper, type, "png");
                storage.write(key, bytes);
                documentKeys.add(key);
                db.update("""
                        INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,
                            media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                        VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                        """, helper, type.name(), key, bytes.length, KycUploadValidator.hash(bytes));
            }
        }
        db.update("""
                INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from,valid_until,active)
                VALUES (?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?,?,?,true)
                """,
                helper, areaLon, areaLat, radiusMeters,
                validFrom.atOffset(ZoneOffset.UTC),
                validUntil == null ? null : validUntil.atOffset(ZoneOffset.UTC));
        return helper;
    }

    private long[] fallbackService() {
        long category = category(true);
        long task = task(category, true);
        db.update("""
                INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from)
                VALUES (?,350.00,1.00,12.00,now()-interval '1 hour')
                """, category);
        return new long[]{category, task};
    }

    private long[] publishedHourlyService(boolean supportsInstant, boolean supportsScheduled) throws Exception {
        long category = category(true);
        long task = task(category, true);
        db.update("""
                INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from)
                VALUES (?,300.00,1.00,10.00,now()-interval '1 hour')
                """, category);
        configurations.draft(admin, category, task, new ServiceConfigurationManagement.Draft(
                "HOURLY",
                json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),
                supportsInstant, supportsScheduled, null, null, 0));
        long rev = db.queryForObject(
                "SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",
                Long.class, task);
        configurations.publish(admin, category, task, rev, 1);
        return new long[]{category, task};
    }

    private JwtAuthenticationToken helperAuth(long helperId) {
        return new JwtAuthenticationToken(
                Jwt.withTokenValue("test").header("alg", "HS256").subject(Long.toString(helperId)).build(),
                List.of(new SimpleGrantedAuthority("ROLE_HELPER")));
    }

    private String helperToken(long helperId) {
        return AdminTestSupport.generateToken(encoder, issuer, appAudience, helperId, "HELPER");
    }

    private Instant futureSlot() {
        return Instant.now().plusSeconds(4 * 3600L).truncatedTo(ChronoUnit.SECONDS);
    }

    private BookingQuoteService.Quote createDirectScheduledQuote(long customer, long category, long task,
            long helper, Instant scheduledAt) throws Exception {
        var draft = json.readTree("{\"categoryId\":" + category + ",\"taskId\":" + task
                + ",\"schemaVersion\":1,\"durationHours\":2,\"fieldValues\":{}}");
        return quotes.create(customer, new BookingQuoteService.Request(
                draft, "SCHEDULED", "22 Scheduled Lane", new BigDecimal("20.000"),
                new BigDecimal("85.000"), scheduledAt, null, "DIRECT", helper));
    }

    @Test
    void scheduledEligibleHelpersDiscoveryFiltersByAreaWindowKycAndAvailabilityWithoutRequiringLiveGps() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = futureSlot();

        // Eligible helper: approved KYC, active future area covering 20,85, completely OFFLINE (no GPS).
        long nearEligible = createHelper(ids[0], true, 20.002, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Farther eligible helper
        long farEligible = createHelper(ids[0], true, 20.015, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Excluded: outside radius
        long outOfArea = createHelper(ids[0], true, 20.500, 85.500, 1000,
                Instant.now().minusSeconds(3600), null);
        // Excluded: area valid_until already expired before scheduledAt
        long expiredWindowArea = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(7200), Instant.now().plusSeconds(600));
        // Excluded: KYC missing / unapproved
        long unapprovedKyc = createHelper(ids[0], false, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Excluded: busy overlapping reservation
        long busyHelper = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long otherCustomer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        long conflictingBooking = db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Conflict',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,2,350,1,12,700)
                RETURNING id
                """, Long.class, otherCustomer, busyHelper, ids[0], scheduledAt.atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation)
                VALUES (?,?,?,?,0)
                """, conflictingBooking, busyHelper,
                scheduledAt.minusSeconds(1800).atOffset(ZoneOffset.UTC),
                scheduledAt.plusSeconds(3600).atOffset(ZoneOffset.UTC));

        String custToken = customerToken();

        api.perform(get("/api/v1/categories/{c}/tasks/{t}/form-config", ids[0], ids[1])
                        .param("assignmentMode", "DIRECT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supportsInstant").value(true))
                .andExpect(jsonPath("$.supportsScheduled").value(true))
                .andExpect(jsonPath("$.scheduling.minimum_advance_seconds").value(3600))
                .andExpect(jsonPath("$.scheduling.horizon_seconds").value(604800));

        var response = api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0]))
                        .param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20.000")
                        .param("longitude", "85.000")
                        .param("bookingMode", "SCHEDULED")
                        .param("scheduledAt", scheduledAt.toString())
                        .param("durationHours", "2"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].helperId").value(nearEligible))
                .andExpect(jsonPath("$.content[0].availableNow").value(false))
                .andExpect(jsonPath("$.content[0].directBookingEligible").value(true))
                .andExpect(jsonPath("$.content[1].helperId").value(farEligible))
                .andReturn();

        var idsReturned = new ArrayList<Long>();
        for (var node : json.readTree(response.getResponse().getContentAsString()).path("content")) {
            idsReturned.add(node.path("helperId").asLong());
        }
        assertThat(idsReturned).doesNotContain(outOfArea, expiredWindowArea, unapprovedKyc, busyHelper);

        // Window and query validations
        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0])).param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20").param("longitude", "85")
                        .param("bookingMode", "SCHEDULED")
                        .param("scheduledAt", Instant.now().plusSeconds(300).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SCHEDULED_TIME_TOO_SOON"));

        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0])).param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20").param("longitude", "85")
                        .param("bookingMode", "SCHEDULED")
                        .param("scheduledAt", Instant.now().plusSeconds(10 * 86400L).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SCHEDULED_TIME_TOO_FAR"));

        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0])).param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20").param("longitude", "85")
                        .param("bookingMode", "INSTANT")
                        .param("scheduledAt", scheduledAt.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SCHEDULE"));
    }

    @Test
    void fullHappyPathFallbackQuoteConfirmExclusiveOfferAndAdvanceAcceptWithoutCapacityPreHold() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = futureSlot();
        long selectedHelper = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long otherHelper = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String custToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");

        String quoteBody = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":2,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Scheduled Direct Road","latitude":20.000,"longitude":85.000,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(ids[0], ids[1], scheduledAt, selectedHelper);
        var quoteResp = api.perform(post("/api/v1/bookings/quote")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(quoteBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignmentMode").value("DIRECT"))
                .andExpect(jsonPath("$.bookingMode").value("SCHEDULED"))
                .andExpect(jsonPath("$.selectedHelperId").value(selectedHelper))
                .andReturn();
        UUID quoteId = UUID.fromString(json.readTree(quoteResp.getResponse().getContentAsString()).path("quoteId").asText());
        assertThat(db.queryForObject("SELECT pricing_source FROM dynamic_booking_quotes WHERE id=?",
                String.class, quoteId)).isEqualTo("CATEGORY_RATE_FALLBACK");

        // Confirm skips pooled scheduled_capacity_holds admission and pins DIRECT before dispatch.work
        String idemKey = "ds-happy-" + UUID.randomUUID();
        var confirmResp = api.perform(post("/api/v1/bookings/confirm")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quoteId\":\"" + quoteId + "\",\"idempotencyKey\":\"" + idemKey + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignmentMode").value("DIRECT"))
                .andExpect(jsonPath("$.selectedHelperId").value(selectedHelper))
                .andReturn();
        // Idempotent confirm replay must return the exact same receipt and never create a duplicate booking
        var replayResp = api.perform(post("/api/v1/bookings/confirm")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quoteId\":\"" + quoteId + "\",\"idempotencyKey\":\"" + idemKey + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(replayResp.getResponse().getContentAsString())
                .isEqualTo(confirmResp.getResponse().getContentAsString());
        long bookingId = json.readTree(confirmResp.getResponse().getContentAsString()).path("bookingId").asLong();

        assertThat(db.queryForObject("SELECT assignment_mode::text FROM bookings WHERE id=?", String.class, bookingId))
                .isEqualTo("DIRECT");
        assertThat(db.queryForObject("SELECT selected_helper_id FROM bookings WHERE id=?", Long.class, bookingId))
                .isEqualTo(selectedHelper);
        assertThat(db.queryForObject("SELECT count(*) FROM scheduled_capacity_holds WHERE booking_id=?",
                Integer.class, bookingId)).isZero();
        assertThat(db.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",
                Integer.class, bookingId)).isEqualTo(1);

        // Dispatch sends exclusive 10m offer only to selectedHelper (not to otherHelper)
        dispatch.dispatch(bookingId);
        List<Long> offeredHelpers = db.queryForList(
                "SELECT helper_id FROM helper_job_offers WHERE booking_id=?", Long.class, bookingId);
        assertThat(offeredHelpers).containsExactly(selectedHelper);
        Timestamp offerCreated = db.queryForObject(
                "SELECT created_at FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Timestamp.class, bookingId, selectedHelper);
        Timestamp offerExpires = db.queryForObject(
                "SELECT expires_at FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Timestamp.class, bookingId, selectedHelper);
        long offerSeconds = java.time.Duration.between(offerCreated.toInstant(), offerExpires.toInstant()).toSeconds();
        assertThat(offerSeconds).isEqualTo(600L);

        // Job-requests shows assignment_mode=DIRECT & future_commitment_required=true only for selectedHelper
        api.perform(get("/api/v1/helpers/me/job-requests")
                        .header("Authorization", "Bearer " + helperToken(selectedHelper)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].booking_id").value(bookingId))
                .andExpect(jsonPath("$.content[0].assignment_mode").value("DIRECT"))
                .andExpect(jsonPath("$.content[0].booking_type").value("SCHEDULED"))
                .andExpect(jsonPath("$.content[0].future_commitment_required").value(true));
        api.perform(get("/api/v1/helpers/me/job-requests")
                        .header("Authorization", "Bearer " + helperToken(otherHelper)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        // Another eligible helper cannot accept
        assertThatThrownBy(() -> dispatch.accept(helperAuth(otherHelper), bookingId))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("JOB_OFFER_NOT_FOUND"));

        // Selected helper accepts WITHOUT live GPS / Redis presence
        api.perform(post("/api/v1/bookings/{id}/accept", bookingId)
                        .header("Authorization", "Bearer " + helperToken(selectedHelper)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSIGNED"));

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, bookingId))
                .isEqualTo("ASSIGNED");
        assertThat(db.queryForObject("SELECT helper_id FROM bookings WHERE id=?", Long.class, bookingId))
                .isEqualTo(selectedHelper);
        assertThat(db.queryForObject(
                "SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND helper_id=? AND released_at IS NULL",
                Integer.class, bookingId, selectedHelper)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",
                String.class, bookingId)).isEqualTo("CONVERTED");
        assertThat(db.queryForObject(
                "SELECT count(*) FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",
                Integer.class, bookingId)).isEqualTo(1);
    }

    @Test
    void publishedConfigurationSupportsScheduledFlagGatingAndScheduledAdvanceDiscoverySkipsDirectBookings() throws Exception {
        long[] instantOnlyIds = publishedHourlyService(true, false);
        long helper = createHelper(instantOnlyIds[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String custToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");
        Instant scheduledAt = futureSlot();

        // Published supports_scheduled=false rejects DIRECT + SCHEDULED without falling back
        api.perform(get("/api/v1/categories/{c}/tasks/{t}/form-config", instantOnlyIds[0], instantOnlyIds[1])
                        .param("assignmentMode", "DIRECT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supportsScheduled").value(false))
                .andExpect(jsonPath("$.scheduling").doesNotExist());

        String blockedQuote = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":1,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Instant Only Rd","latitude":20,"longitude":85,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(instantOnlyIds[0], instantOnlyIds[1], scheduledAt, helper);
        api.perform(post("/api/v1/bookings/quote")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(blockedQuote))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SERVICE_CONFIGURATION"));

        // Direct call to ScheduledAdvanceDiscoveryService skips DIRECT bookings cleanly
        long[] scheduledIds = publishedHourlyService(false, true);
        long directHelper = createHelper(scheduledIds[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long backupHelper = createHelper(scheduledIds[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        var quote = createDirectScheduledQuote(customer, scheduledIds[0], scheduledIds[1], directHelper, scheduledAt);
        var receipt = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(quote.quoteId()), "published-sched-" + UUID.randomUUID()));

        scheduledDiscovery.discover(receipt.bookingId());
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Integer.class, receipt.bookingId(), backupHelper)).isZero();

        dispatch.dispatch(receipt.bookingId());
        assertThat(db.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",
                Long.class, receipt.bookingId())).containsExactly(directHelper);
    }

    @Test
    void helperRejectsOfferAndExpiredOfferTransitionToNoHelperWithoutPooledFallback() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = futureSlot();
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Another eligible helper exists nearby and must NEVER receive a fallback offer
        long otherEligible = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        // Case 1: Selected helper rejects -> NO_HELPER + booking.no_helper
        var rejectQuote = createDirectScheduledQuote(customer, ids[0], ids[1], selected, scheduledAt);
        var rejectReceipt = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(rejectQuote.quoteId()), "ds-reject-" + UUID.randomUUID()));
        dispatch.dispatch(rejectReceipt.bookingId());
        dispatch.reject(helperAuth(selected), rejectReceipt.bookingId());
        dispatch.timeout(rejectReceipt.bookingId());

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?",
                String.class, rejectReceipt.bookingId())).isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Integer.class, rejectReceipt.bookingId(), otherEligible)).isZero();
        assertThat(db.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='booking.no_helper'",
                Integer.class, rejectReceipt.bookingId())).isEqualTo(1);

        // Case 2: Offer expires -> EXPIRED offer -> NO_HELPER + booking.no_helper (no pooled fallback)
        var expireQuote = createDirectScheduledQuote(customer, ids[0], ids[1], selected, scheduledAt);
        var expireReceipt = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(expireQuote.quoteId()), "ds-expire-" + UUID.randomUUID()));
        dispatch.dispatch(expireReceipt.bookingId());
        db.update("""
                UPDATE helper_dispatch_attempts SET expires_at=now()-interval '1 minute' WHERE booking_id=?
                """, expireReceipt.bookingId());
        db.update("""
                UPDATE helper_job_offers SET created_at=now()-interval '15 minutes', expires_at=now()-interval '1 minute' WHERE booking_id=?
                """, expireReceipt.bookingId());
        dispatch.timeout(expireReceipt.bookingId());

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?",
                String.class, expireReceipt.bookingId())).isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                String.class, expireReceipt.bookingId(), selected)).isEqualTo("EXPIRED");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Integer.class, expireReceipt.bookingId(), otherEligible)).isZero();
    }

    @Test
    void cancelAfterAcceptAndReconfirmationOrIneligibilityFailuresCloseAsNoHelperWithoutSearching() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt1 = futureSlot();
        Instant scheduledAt2 = scheduledAt1.plusSeconds(4 * 3600L);
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        createHelper(ids[0], true, 20.000, 85.000, 5000, Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        // Case 1: Helper cancels after acceptance -> NO_HELPER (never SEARCHING, no new dispatch.work)
        var q1 = createDirectScheduledQuote(customer, ids[0], ids[1], selected, scheduledAt1);
        var r1 = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(q1.quoteId()), "ds-cancel-" + UUID.randomUUID()));
        dispatch.dispatch(r1.bookingId());
        dispatch.accept(helperAuth(selected), r1.bookingId());
        int dispatchWorkBeforeCancel = db.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",
                Integer.class, r1.bookingId());

        helperJobs.cancel(helperAuth(selected), r1.bookingId(), "Family emergency");

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, r1.bookingId()))
                .isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT helper_id FROM bookings WHERE id=?", Long.class, r1.bookingId())).isNull();
        assertThat(db.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?", Integer.class, r1.bookingId()))
                .isEqualTo(1);
        assertThat(db.queryForObject(
                "SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",
                Integer.class, r1.bookingId())).isZero();
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",
                String.class, r1.bookingId())).isEqualTo("RELEASED");
        assertThat(db.queryForObject(
                "SELECT readiness_assessment FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",
                String.class, r1.bookingId())).isEqualTo("DIRECT_ASSIGNMENT_CLOSED");
        assertThat(db.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",
                Integer.class, r1.bookingId())).isEqualTo(dispatchWorkBeforeCancel);
        assertThat(db.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='booking.no_helper'",
                Integer.class, r1.bookingId())).isEqualTo(1);

        // Case 2: Reconfirmation deadline expires -> replacement triggers -> NO_HELPER
        var q2 = createDirectScheduledQuote(customer, ids[0], ids[1], selected, scheduledAt2);
        var r2 = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(q2.quoteId()), "ds-reconfirm-" + UUID.randomUUID()));
        dispatch.dispatch(r2.bookingId());
        dispatch.accept(helperAuth(selected), r2.bookingId());
        db.update("""
                UPDATE scheduled_fulfilment_assignments
                SET reminder_due_at=now()-interval '20 minutes',
                    reconfirmation_due_at=now()-interval '10 minutes',
                    reconfirmation_deadline_at=now()-interval '1 minute'
                WHERE booking_id=?
                """, r2.bookingId());
        reconfirmation.expire(r2.bookingId(), 0);
        assertThat(db.queryForObject(
                "SELECT reconfirmation_status FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",
                String.class, r2.bookingId())).isEqualTo("MISSED");
        ScheduledReplacementService.Result replacementResult = new TransactionTemplate(txManager)
                .execute(status -> replacement.replaceCurrent(r2.bookingId(), 0, "RECONFIRMATION_MISSED", null));
        assertThat(replacementResult).isNotNull();
        assertThat(replacementResult.status()).isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, r2.bookingId()))
                .isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",
                Integer.class, r2.bookingId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='booking.no_helper'",
                Integer.class, r2.bookingId())).isEqualTo(1);
    }

    @Test
    void concurrentConfirmationsOnConflictingScheduleRejectSecondOrBlockDoubleReservation() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = futureSlot();
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long c1 = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        long c2 = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        var q1 = createDirectScheduledQuote(c1, ids[0], ids[1], selected, scheduledAt);
        var q2 = createDirectScheduledQuote(c2, ids[0], ids[1], selected, scheduledAt.plusSeconds(1800));
        var r1 = confirmations.confirm(c1, new BookingConfirmationService.Request(
                UUID.fromString(q1.quoteId()), "conc-1-" + UUID.randomUUID()));
        var r2 = confirmations.confirm(c2, new BookingConfirmationService.Request(
                UUID.fromString(q2.quoteId()), "conc-2-" + UUID.randomUUID()));

        dispatch.dispatch(r1.bookingId());
        dispatch.dispatch(r2.bookingId());

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (long bookingId : List.of(r1.bookingId(), r2.bookingId())) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        dispatch.accept(helperAuth(selected), bookingId);
                        return 200;
                    } catch (ApiException ex) {
                        return ex.getStatus().value();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> outcomes = new ArrayList<>();
            for (Future<Integer> future : futures) {
                outcomes.add(future.get(20, TimeUnit.SECONDS));
            }
            assertThat(outcomes).containsExactlyInAnyOrder(200, 409);
            assertThat(db.queryForObject(
                    "SELECT count(*) FROM helper_booking_reservations WHERE helper_id=? AND released_at IS NULL",
                    Integer.class, selected)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void directScheduledAndAutomaticInstantAcceptancesCannotCommitConflictingReservations() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = Instant.now().plusSeconds(90 * 60L).truncatedTo(ChronoUnit.SECONDS);
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        Instant locationTime = Instant.now().truncatedTo(ChronoUnit.MICROS);
        presence.online(selected, locationTime);
        presence.location(selected, new LocationRequest(20.000, 85.000, 5d, locationTime), locationTime);
        db.update("""
                INSERT INTO helper_locations(helper_id,location,updated_at)
                VALUES (?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?)
                ON CONFLICT(helper_id) DO UPDATE SET location=EXCLUDED.location,updated_at=EXCLUDED.updated_at
                """, selected, 85.000, 20.000, locationTime.atOffset(ZoneOffset.UTC));

        long automaticCustomer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        var automatic = customerBookings.createBooking(automaticCustomer, new CustomerBookingCreateRequest(
                ids[0], List.of(ids[1]), "Automatic instant conflict", new BigDecimal("20.000"),
                new BigDecimal("85.000"), null, new BigDecimal("2.0"), null));

        dispatch.dispatch(automatic.id());
        int fanoutPages = 0;
        while (fanout.preparing(automatic.id())) {
            fanout.page(automatic.id());
            assertThat(++fanoutPages).as("automatic dispatch fanout page count").isLessThan(100);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND status='PENDING'",
                Integer.class, automatic.id(), selected)).isEqualTo(1);

        // Publish the overlapping future commitment after instant discovery has offered the helper.
        long directCustomer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        var quote = createDirectScheduledQuote(directCustomer, ids[0], ids[1], selected, scheduledAt);
        var direct = confirmations.confirm(directCustomer, new BookingConfirmationService.Request(
                UUID.fromString(quote.quoteId()), "direct-auto-race-" + UUID.randomUUID()));
        dispatch.dispatch(direct.bookingId());
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND status='PENDING'",
                Integer.class, direct.bookingId(), selected)).isEqualTo(1);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (long bookingId : List.of(direct.bookingId(), automatic.id())) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        dispatch.accept(helperAuth(selected), bookingId);
                        return "ACCEPTED";
                    } catch (ApiException conflict) {
                        return conflict.getCode();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> future : futures) outcomes.add(future.get(20, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter("ACCEPTED"::equals).count()).isEqualTo(1);
            String conflict = outcomes.stream().filter(result -> !"ACCEPTED".equals(result)).findFirst().orElseThrow();
            assertThat(conflict).isIn("SCHEDULE_CONFLICT", "HELPER_UNAVAILABLE");
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM helper_booking_reservations
                    WHERE helper_id=? AND released_at IS NULL AND booking_id IN (?,?)
                    """, Integer.class, selected, direct.bookingId(), automatic.id())).isEqualTo(1);
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM bookings WHERE helper_id=? AND status IN ('ASSIGNED','EN_ROUTE','STARTED')
                      AND id IN (?,?)
                    """, Integer.class, selected, direct.bookingId(), automatic.id())).isEqualTo(1);
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM helper_booking_reservations a JOIN helper_booking_reservations b
                      ON a.helper_id=b.helper_id AND a.booking_id<b.booking_id
                     AND a.released_at IS NULL AND b.released_at IS NULL
                     AND tstzrange(a.occupied_start,a.occupied_end,'[)') && tstzrange(b.occupied_start,b.occupied_end,'[)')
                    WHERE a.helper_id=? AND a.booking_id IN (?,?) AND b.booking_id IN (?,?)
                    """, Integer.class, selected, direct.bookingId(), automatic.id(), direct.bookingId(), automatic.id()))
                    .isZero();
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void farLiveGpsStillEligibleForScheduledAreaAndExplicitEmptyWindowsAndInvalidTimesRejectOnQuote() throws Exception {
        long[] ids = fallbackService();
        Instant scheduledAt = futureSlot();
        long helper = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Online in Redis >100km away from (20.0, 85.0); must STILL qualify for future scheduled area!
        Instant gpsTime = Instant.now().minusSeconds(5);
        presence.online(helper, gpsTime);
        presence.location(helper, new LocationRequest(21.0, 86.0, 5d, gpsTime), gpsTime);

        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String custToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");

        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0])).param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20.000").param("longitude", "85.000")
                        .param("bookingMode", "SCHEDULED").param("scheduledAt", scheduledAt.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].helperId").value(helper))
                .andExpect(jsonPath("$.content[0].availableNow").value(true));

        // Quote validates <60m and >7d directly on /api/v1/bookings/quote
        String tooSoon = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":2,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Scheduled Lane","latitude":20,"longitude":85,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(ids[0], ids[1], Instant.now().plusSeconds(300).truncatedTo(ChronoUnit.SECONDS), helper);
        api.perform(post("/api/v1/bookings/quote").header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(tooSoon))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SCHEDULED_TIME_TOO_SOON"));

        String tooFar = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":2,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Scheduled Lane","latitude":20,"longitude":85,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(ids[0], ids[1], Instant.now().plusSeconds(10 * 86400L).truncatedTo(ChronoUnit.SECONDS), helper);
        api.perform(post("/api/v1/bookings/quote").header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(tooFar))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SCHEDULED_TIME_TOO_FAR"));

        // Explicitly empty availability windows exclude helper from discovery and reject quote with 409 HELPER_UNAVAILABLE
        db.update("""
                INSERT INTO helper_scheduling_preferences(helper_id,availability_configured,updated_at)
                VALUES (?,true,now()) ON CONFLICT(helper_id) DO UPDATE SET availability_configured=true
                """, helper);
        api.perform(get("/api/v1/customers/me/eligible-helpers")
                        .header("Authorization", "Bearer " + custToken)
                        .param("categoryId", Long.toString(ids[0])).param("taskId", Long.toString(ids[1]))
                        .param("latitude", "20.000").param("longitude", "85.000")
                        .param("bookingMode", "SCHEDULED").param("scheduledAt", scheduledAt.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        String validBody = """
                {"bookingDraft":{"categoryId":%d,"taskId":%d,"schemaVersion":1,"durationHours":2,"fieldValues":{}},
                 "bookingMode":"SCHEDULED","scheduledAt":"%s",
                 "addressText":"22 Scheduled Lane","latitude":20,"longitude":85,
                 "assignmentMode":"DIRECT","selectedHelperId":%d}
                """.formatted(ids[0], ids[1], scheduledAt, helper);
        api.perform(post("/api/v1/bookings/quote").header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(validBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HELPER_UNAVAILABLE"));

        // Re-enabling unconfigured windows allows quote & reservation conflicts also return 409 HELPER_UNAVAILABLE
        db.update("UPDATE helper_scheduling_preferences SET availability_configured=false WHERE helper_id=?", helper);
        long otherBooking = db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Overlap',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,2,350,1,12,700)
                RETURNING id
                """, Long.class, customer, helper, ids[0], scheduledAt.atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation)
                VALUES (?,?,?,?,0)
                """, otherBooking, helper,
                scheduledAt.minusSeconds(1800).atOffset(ZoneOffset.UTC),
                scheduledAt.plusSeconds(3600).atOffset(ZoneOffset.UTC));
        api.perform(post("/api/v1/bookings/quote").header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON).content(validBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HELPER_UNAVAILABLE"));
    }

    @Test
    void failedReconfirmationResponseAndFailedReadinessCloseAsNoHelperAndCustomerCancelReleasesHold() throws Exception {
        long[] ids = fallbackService();
        Instant slotA = futureSlot();
        Instant slotB = slotA.plusSeconds(4 * 3600L);
        Instant slotC = slotA.plusSeconds(8 * 3600L);
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        // Nearby eligible backup helper must never receive an offer
        long backup = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        String custToken = AdminTestSupport.generateToken(encoder, issuer, appAudience, customer, "CUSTOMER");

        // Case A: Helper responds UNAVAILABLE to reconfirmation -> outbox replacement -> NO_HELPER
        var qA = createDirectScheduledQuote(customer, ids[0], ids[1], selected, slotA);
        var rA = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(qA.quoteId()), "ds-unavail-" + UUID.randomUUID()));
        dispatch.dispatch(rA.bookingId());
        dispatch.accept(helperAuth(selected), rA.bookingId());
        reconfirmation.respond(helperAuth(selected), rA.bookingId(), 0, false);
        long replOutboxA = db.queryForObject("""
                SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
                  AND aggregate_id=? AND event_type='scheduled.replacement.requested'
                """, Long.class, rA.bookingId());
        outboxWorker.consume(replOutboxA);

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, rA.bookingId()))
                .isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT assignment_mode::text FROM bookings WHERE id=?", String.class, rA.bookingId()))
                .isEqualTo("DIRECT");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Integer.class, rA.bookingId(), backup)).isZero();

        // Case B: Readiness fails (helper offline / no GPS at readiness_due_at) -> outbox replacement -> NO_HELPER
        var qB = createDirectScheduledQuote(customer, ids[0], ids[1], selected, slotB);
        var rB = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(qB.quoteId()), "ds-ready-" + UUID.randomUUID()));
        dispatch.dispatch(rB.bookingId());
        dispatch.accept(helperAuth(selected), rB.bookingId());
        reconfirmation.respond(helperAuth(selected), rB.bookingId(), 0, true);
        db.update("""
                UPDATE scheduled_fulfilment_assignments
                SET reminder_due_at=now()-interval '30 minutes',
                    reconfirmation_due_at=now()-interval '20 minutes',
                    reconfirmation_deadline_at=now()-interval '10 minutes',
                    readiness_due_at=now()-interval '1 minute'
                WHERE booking_id=? AND assignment_generation=0
                """, rB.bookingId());
        readiness.verify(rB.bookingId(), 0);
        assertThat(db.queryForObject(
                "SELECT readiness_status FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",
                String.class, rB.bookingId())).isEqualTo("UNAVAILABLE");
        long replOutboxB = db.queryForObject("""
                SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
                  AND aggregate_id=? AND event_type='scheduled.replacement.requested'
                """, Long.class, rB.bookingId());
        outboxWorker.consume(replOutboxB);

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, rB.bookingId()))
                .isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",
                Integer.class, rB.bookingId())).isZero();
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",
                String.class, rB.bookingId())).isEqualTo("RELEASED");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",
                Integer.class, rB.bookingId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='booking.no_helper'",
                Integer.class, rB.bookingId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND helper_id=?",
                Integer.class, rB.bookingId(), backup)).isZero();

        // Case C: Customer cancel on accepted DIRECT+SCHEDULED releases reservation and capacity hold
        var qC = createDirectScheduledQuote(customer, ids[0], ids[1], selected, slotC);
        var rC = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(qC.quoteId()), "ds-custcancel-" + UUID.randomUUID()));
        dispatch.dispatch(rC.bookingId());
        dispatch.accept(helperAuth(selected), rC.bookingId());

        var cancelRes = customerBookings.cancelBooking(
                customer, rC.bookingId(), new BookingCancellationRequest("Schedule changed"));
        assertThat(cancelRes.status()).isEqualTo("CANCELLED");

        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, rC.bookingId()))
                .isEqualTo("CANCELLED");
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",
                Integer.class, rC.bookingId())).isZero();
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",
                String.class, rC.bookingId())).isEqualTo("RELEASED");
    }

    @Test
    void outboxDuplicateDeliveryCreatesNoDuplicatesAndConcurrentTimeoutDoesNotDeadlock() throws Exception {
        long[] ids = fallbackService();
        Instant slotA = futureSlot();
        Instant slotB = slotA.plusSeconds(4 * 3600L);
        long selected = createHelper(ids[0], true, 20.000, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        // Part 1: Duplicate delivery of dispatch.work and customer booking.assigned creates zero duplicates
        var qA = createDirectScheduledQuote(customer, ids[0], ids[1], selected, slotA);
        var rA = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(qA.quoteId()), "ds-dupoutbox-" + UUID.randomUUID()));
        long dispatchWorkId = db.queryForObject("""
                SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
                  AND aggregate_id=? AND event_type='dispatch.work'
                """, Long.class, rA.bookingId());
        outboxWorker.consume(dispatchWorkId);
        outboxWorker.consume(dispatchWorkId);

        assertThat(db.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",
                Integer.class, rA.bookingId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",
                Integer.class, rA.bookingId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.timeout'",
                Integer.class, rA.bookingId())).isEqualTo(1);

        dispatch.accept(helperAuth(selected), rA.bookingId());
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",
                Integer.class, rA.bookingId())).isEqualTo(1);
        long assignedCustomerOutbox = db.queryForObject("""
                SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
                  AND aggregate_id=? AND event_type='booking.assigned'
                  AND (payload->>'recipient_user_id')::bigint=?
                """, Long.class, rA.bookingId(), customer);
        outboxWorker.consume(assignedCustomerOutbox);
        outboxWorker.consume(assignedCustomerOutbox);
        assertThat(db.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",
                Integer.class, assignedCustomerOutbox)).isEqualTo(1);

        // Part 2: Concurrent outbox timeout consumption vs direct dispatch.timeout(bookingId) has no deadlock
        var qB = createDirectScheduledQuote(customer, ids[0], ids[1], selected, slotB);
        var rB = confirmations.confirm(customer, new BookingConfirmationService.Request(
                UUID.fromString(qB.quoteId()), "ds-conctimeout-" + UUID.randomUUID()));
        dispatch.dispatch(rB.bookingId());
        db.update("UPDATE helper_dispatch_attempts SET expires_at=now()-interval '1 minute' WHERE booking_id=?", rB.bookingId());
        db.update("UPDATE helper_job_offers SET created_at=now()-interval '15 minutes', expires_at=now()-interval '1 minute' WHERE booking_id=?", rB.bookingId());
        long timeoutOutboxId = db.queryForObject("""
                SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
                  AND aggregate_id=? AND event_type='dispatch.timeout'
                """, Long.class, rB.bookingId());
        db.update("UPDATE outbox SET available_at=now()-interval '1 second' WHERE id=?", timeoutOutboxId);

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> f1 = pool.submit(() -> {
                ready.countDown();
                try { start.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                outboxWorker.consume(timeoutOutboxId);
            });
            Future<?> f2 = pool.submit(() -> {
                ready.countDown();
                try { start.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                dispatch.timeout(rB.bookingId());
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            f1.get(20, TimeUnit.SECONDS);
            f2.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, rB.bookingId()))
                .isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='booking.no_helper'",
                Integer.class, rB.bookingId())).isEqualTo(1);
    }

    @Test
    void directScheduledQuoteEnforcesConfiguredPreServiceBufferOverlappingReservationAndAllowsOfflineHelper() throws Exception {
        long[] ids = fallbackService();
        // Offline helper (no Redis presence) covering tomorrow 07:00..16:00 UTC
        Instant anchorDayTenAm = java.time.LocalDate.now(ZoneOffset.UTC).plusDays(1)
                .atTime(10, 0).toInstant(ZoneOffset.UTC);
        long offlineHelper = createHelper(ids[0], true, 20.001, 85.000, 5000,
                Instant.now().minusSeconds(3600), null);
        long otherCustomer = AdminTestSupport.createCustomerUser(db, "ACTIVE");

        // Committed SCHEDULED job 10:00..12:00 with reservation covering 10:00..12:15
        long committed = db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    assigned_at,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Committed 10:00 slot',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,?,2,350,1,12,700)
                RETURNING id
                """, Long.class, otherCustomer, offlineHelper, ids[0],
                Instant.now().atOffset(ZoneOffset.UTC), anchorDayTenAm.atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation)
                VALUES (?,?,?,?,0)
                """, committed, offlineHelper,
                anchorDayTenAm.atOffset(ZoneOffset.UTC),
                anchorDayTenAm.plusSeconds(2 * 3600 + 15 * 60).atOffset(ZoneOffset.UTC));

        long customer = AdminTestSupport.createCustomerUser(db, "ACTIVE");
        java.time.Duration configuredBuffer = scheduledPolicy.preServiceBuffer();

        // Ends 09:00 before 10:00 (1h gap >= configuredBuffer) + offline helper -> Eligible
        var draftOneHour = json.readTree("{\"categoryId\":" + ids[0] + ",\"taskId\":" + ids[1]
                + ",\"schemaVersion\":1,\"durationHours\":1,\"fieldValues\":{}}");
        var endsNine = quotes.create(customer, new BookingQuoteService.Request(
                draftOneHour, "SCHEDULED", "22 Direct St", new BigDecimal("20.000"),
                new BigDecimal("85.000"), anchorDayTenAm.minusSeconds(2 * 3600L), null, "DIRECT", offlineHelper));
        assertThat(endsNine.selectedHelperId()).isEqualTo(offlineHelper);

        // Ends 09:30 before 10:00 (30m gap), evaluated against configured buffer property
        var exactGap = java.time.Duration.ofMinutes(30);
        Instant startEightThirty = anchorDayTenAm.minusSeconds(90 * 60L);
        var reqNineThirty = new BookingQuoteService.Request(
                draftOneHour, "SCHEDULED", "22 Direct St", new BigDecimal("20.000"),
                new BigDecimal("85.000"), startEightThirty, null, "DIRECT", offlineHelper);
        if (exactGap.compareTo(configuredBuffer) >= 0) {
            assertThat(quotes.create(customer, reqNineThirty).selectedHelperId()).isEqualTo(offlineHelper);
        } else {
            assertThatThrownBy(() -> quotes.create(customer, reqNineThirty))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("HELPER_UNAVAILABLE"));
        }

        // Ends 09:45 before 10:00 (15m gap < configuredBuffer) -> Ineligible
        assertThatThrownBy(() -> quotes.create(customer, new BookingQuoteService.Request(
                draftOneHour, "SCHEDULED", "22 Direct St", new BigDecimal("20.000"),
                new BigDecimal("85.000"), anchorDayTenAm.minusSeconds(75 * 60L), null, "DIRECT", offlineHelper)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("HELPER_UNAVAILABLE"));

        // Overlaps existing 10:00..12:00 reservation -> Ineligible
        assertThatThrownBy(() -> quotes.create(customer, new BookingQuoteService.Request(
                draftOneHour, "SCHEDULED", "22 Direct St", new BigDecimal("20.000"),
                new BigDecimal("85.000"), anchorDayTenAm.plusSeconds(1800L), null, "DIRECT", offlineHelper)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("HELPER_UNAVAILABLE"));
    }
}
