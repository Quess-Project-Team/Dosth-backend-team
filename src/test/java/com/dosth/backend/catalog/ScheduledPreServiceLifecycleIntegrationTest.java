package com.dosth.backend.catalog;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.HelperJobService;
import com.dosth.backend.service.HelperOvertimeService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "helper.mobile.redis-key-prefix=dosth:helper-mobile:test:scheduled-protection:",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true",
        "scheduled-fulfilment.pre-service-buffer=PT30M"
})
class ScheduledPreServiceLifecycleIntegrationTest extends CatalogApiTestSupport {
    @Autowired HelperJobService jobs;
    @Autowired HelperOvertimeService overtime;
    @MockitoSpyBean(name="helperMobileClock") java.time.Clock testClock;

    @Test void lateActualStartRejectsBeforeOtpOrReservationMutation() {
        Work work=assignedJob();
        jobs.enRoute(auth(work.helper(),"HELPER"),work.booking());
        jobs.arrived(auth(work.helper(),"HELPER"),work.booking());
        Instant committedStart=work.assignedAt().plus(2,ChronoUnit.HOURS);
        addScheduledCommitment(work,committedStart);

        Mockito.doReturn(work.assignedAt().plus(13,ChronoUnit.MINUTES)).when(testClock).instant();
        var code=jobs.issueStartOtp(auth(work.customer(),"CUSTOMER"),work.booking());
        var session=db.queryForMap("SELECT start_otp_hash,otp_attempt_count,otp_verified_at,started_at FROM job_sessions WHERE booking_id=?",work.booking());
        var reservation=db.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",work.booking());
        Mockito.doReturn(work.assignedAt().plus(15,ChronoUnit.MINUTES)).when(testClock).instant();

        assertThatThrownBy(()->jobs.start(auth(work.helper(),"HELPER"),work.booking(),code.code()))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("SCHEDULE_CONFLICT");

        assertThat(db.queryForMap("SELECT start_otp_hash,otp_attempt_count,otp_verified_at,started_at FROM job_sessions WHERE booking_id=?",work.booking()))
                .isEqualTo(session);
        assertThat(db.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",work.booking()))
                .isEqualTo(reservation);
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,work.booking())).isEqualTo("EN_ROUTE");
    }

    @Test void overtimeThatConsumesTheProtectedGapLeavesTheReservationUnchanged() {
        Work work=assignedJob();
        jobs.enRoute(auth(work.helper(),"HELPER"),work.booking());
        jobs.arrived(auth(work.helper(),"HELPER"),work.booking());
        var code=jobs.issueStartOtp(auth(work.customer(),"CUSTOMER"),work.booking());
        var started=jobs.start(auth(work.helper(),"HELPER"),work.booking(),code.code());
        addScheduledCommitment(work,started.startedAt().plus(145,ChronoUnit.MINUTES));
        var request=overtime.request(auth(work.helper(),"HELPER"),work.booking(),30);
        var reservation=db.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",work.booking());

        assertThatThrownBy(()->overtime.decide(auth(work.customer(),"CUSTOMER"),work.booking(),request.id(),true))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("SCHEDULE_CONFLICT");

        assertThat(db.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",work.booking()))
                .isEqualTo(reservation);
        assertThat(db.queryForObject("SELECT status FROM helper_overtime_requests WHERE id=?",String.class,request.id())).isEqualTo("PENDING");
    }

    @Test void overtimeThatLeavesTheProtectedGapRemainsApprovable() {
        Work work=assignedJob();
        jobs.enRoute(auth(work.helper(),"HELPER"),work.booking());
        jobs.arrived(auth(work.helper(),"HELPER"),work.booking());
        var code=jobs.issueStartOtp(auth(work.customer(),"CUSTOMER"),work.booking());
        var started=jobs.start(auth(work.helper(),"HELPER"),work.booking(),code.code());
        addScheduledCommitment(work,started.startedAt().plus(180,ChronoUnit.MINUTES));
        var request=overtime.request(auth(work.helper(),"HELPER"),work.booking(),30);

        var decision=overtime.decide(auth(work.customer(),"CUSTOMER"),work.booking(),request.id(),true);

        assertThat(decision.status()).isEqualTo("APPROVED");
        assertThat(db.queryForObject("SELECT status FROM helper_overtime_requests WHERE id=?",String.class,request.id())).isEqualTo("APPROVED");
        assertThat(db.queryForObject("SELECT occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",OffsetDateTime.class,work.booking()))
                .isEqualTo(started.startedAt().plus(135,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC));
    }

    private record Work(long customer,long helper,long category,long booking,Instant assignedAt) {}

    private Work assignedJob() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        long category=category(true);
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,category);
        Instant assigned=Instant.now().truncatedTo(ChronoUnit.MICROS);
        long booking=db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at)
                VALUES (?,?,?,'INSTANT','ASSIGNED','Active hourly service',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,
                    1.5,300,1,10,450,?) RETURNING id
                """,Long.class,customer,helper,category,assigned.atOffset(ZoneOffset.UTC));
        db.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end) VALUES (?,?,?,?)",
                booking,helper,assigned.atOffset(ZoneOffset.UTC),assigned.plus(105,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC));
        return new Work(customer,helper,category,booking,assigned);
    }

    private void addScheduledCommitment(Work work,Instant start) {
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        long scheduled=db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    assigned_at,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Protected future service',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,?,1,300,1,10,300) RETURNING id
                """,Long.class,work.customer(),work.helper(),work.category(),now.atOffset(ZoneOffset.UTC),start.atOffset(ZoneOffset.UTC));
        db.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation) VALUES (?,?,?,?,0)",
                scheduled,work.helper(),start.atOffset(ZoneOffset.UTC),start.plus(75,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,
                    reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at)
                VALUES (?,0,?,?,?,?,?,?)
                """,scheduled,work.helper(),start.atOffset(ZoneOffset.UTC),start.minus(60,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC),
                start.minus(60,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC),start.minus(45,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC),
                start.minus(30,ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC));
    }

    private JwtAuthenticationToken auth(long actor,String role) {
        return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256")
                .subject(Long.toString(actor)).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("token_type","access").claim("roles",List.of(role)).build(),
                List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    }
}
