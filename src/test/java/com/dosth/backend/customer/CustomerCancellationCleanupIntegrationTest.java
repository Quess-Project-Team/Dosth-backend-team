package com.dosth.backend.customer;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.BookingCancellationRequest;
import com.dosth.backend.service.CustomerBookingService;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class CustomerCancellationCleanupIntegrationTest {
    private static final String SCHEMA="cancellation_"+UUID.randomUUID().toString().replace("-", "");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))throw new IllegalStateException("Dedicated database required");
        r.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA+",public");
        r.add("spring.flyway.schemas",()->SCHEMA);r.add("spring.flyway.default-schema",()->SCHEMA);r.add("helper.workflows.enabled",()->false);
        r.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerBookingService bookings;
    @Autowired PlatformTransactionManager transactions;
    long customer,helper,booking;
    @BeforeEach void fixtures(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        customer=AdminTestSupport.createCustomerUser(jdbc,"ACTIVE");helper=AdminTestSupport.createHelperUser(jdbc,"APPROVED");
        long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"cancel-"+UUID.randomUUID());
        booking=jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT','ASSIGNED','Isolated cancellation',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,customer,helper,category);
        long attempt=jdbc.queryForObject("INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,1,5000,'OPEN',now()+interval '1 minute') RETURNING id",Long.class,booking);
        jdbc.update("INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,expires_at) VALUES (?,?,?,'PENDING',now()+interval '1 minute')",attempt,booking,helper);
        jdbc.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end) VALUES (?,?,now(),now()+interval '1 hour')",booking,helper);
        jdbc.update("INSERT INTO helper_overtime_requests(booking_id,helper_id,additional_minutes,status,expires_at) VALUES (?,?,30,'PENDING',now()+interval '1 minute')",booking,helper);
        jdbc.update("INSERT INTO job_sessions(booking_id,start_otp_hash,otp_expires_at) VALUES (?,'synthetic-verifier',now()+interval '5 minutes')",booking);
    }
    @Test void disabledWorkflowCancellationCleansArtifactsAndRetriesIdempotently(){
        assertThat(bookings.cancelBooking(customer,booking,new BookingCancellationRequest("Cannot attend")).status()).isEqualTo("CANCELLED");
        bookings.cancelBooking(customer,booking,new BookingCancellationRequest("Retry"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=?",String.class,booking)).isEqualTo("WITHDRAWN");
        assertThat(jdbc.queryForObject("SELECT status FROM helper_dispatch_attempts WHERE booking_id=?",String.class,booking)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,booking)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM helper_overtime_requests WHERE booking_id=?",String.class,booking)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT start_otp_hash IS NULL AND otp_expires_at IS NULL FROM job_sessions WHERE booking_id=?",Boolean.class,booking)).isTrue();
    }
    @Test void reasonAndOwnershipAreValidatedWithoutMutation(){
        assertThatThrownBy(()->bookings.cancelBooking(customer,booking,new BookingCancellationRequest(" "))).isInstanceOf(ApiException.class);
        long foreign=AdminTestSupport.createCustomerUser(jdbc,"ACTIVE");
        assertThatThrownBy(()->bookings.cancelBooking(foreign,booking,new BookingCancellationRequest("Not mine"))).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("ASSIGNED");
    }
    @Test void successfulVerificationBlocksEvenAnInconsistentAssignedState(){
        jdbc.update("UPDATE job_sessions SET otp_verified_at=now() WHERE booking_id=?",booking);
        assertThatThrownBy(()->bookings.cancelBooking(customer,booking,new BookingCancellationRequest("Too late"))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("CANCELLATION_POLICY_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isZero();
    }
    @Test void outerRollbackPreservesAllWorkflowArtifacts(){
        new TransactionTemplate(transactions).executeWithoutResult(tx->{bookings.cancelBooking(customer,booking,new BookingCancellationRequest("Rollback"));tx.setRollbackOnly();});
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=?",String.class,booking)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,booking)).isTrue();
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,booking)).isEqualTo("synthetic-verifier");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isZero();
    }
}
