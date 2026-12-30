package com.dosth.backend.customer;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.repository.CustomerBookingRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class CustomerBookingTrackingIntegrationTest {
    private static final String SCHEMA="tracking_"+UUID.randomUUID().toString().replace("-", "");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r) {
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))
            throw new IllegalStateException("Dedicated test database required");
        r.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA+",public");
        r.add("spring.flyway.schemas",()->SCHEMA);
        r.add("spring.flyway.default-schema",()->SCHEMA);
        r.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("helper.workflows.enabled",()->false);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerBookingRepository bookings;
    long customer,helper,category;
    @BeforeEach void fixtures() {
        customer=AdminTestSupport.createCustomerUser(jdbc,"ACTIVE");
        helper=AdminTestSupport.createHelperUser(jdbc,"APPROVED");
        category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"tracking-"+UUID.randomUUID());
    }
    private long booking(Long assigned) {
        return jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT',?::booking_status,'Isolated tracking fixture',
                ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,customer,assigned,category,assigned==null?"SEARCHING":"ASSIGNED");
    }
    @Test void assignedBookingExtractsLatitudeAndLongitudeFromMigratedGeography() {
        long id=booking(helper);
        jdbc.update("INSERT INTO helper_locations(helper_id,location) VALUES (?,ST_SetSRID(ST_MakePoint(85.25,20.75),4326)::geography)",helper);
        var result=bookings.getTracking(id,customer).orElseThrow();
        assertThat(result.bookingId()).isEqualTo(id);
        assertThat(result.helperId()).isEqualTo(helper);
        assertThat(result.helperLatitude()).isEqualTo(20.75);
        assertThat(result.helperLongitude()).isEqualTo(85.25);
        assertThat(result.lastLocationAt()).isNotNull();
    }
    @Test void unassignedBookingReturnsNullableHelperLocation() {
        var result=bookings.getTracking(booking(null),customer).orElseThrow();
        assertThat(result.helperId()).isNull();
        assertThat(result.helperLatitude()).isNull();
        assertThat(result.helperLongitude()).isNull();
        assertThat(result.lastLocationAt()).isNull();
    }
    @Test void assignedHelperWithoutLocationIsSafe() {
        var result=bookings.getTracking(booking(helper),customer).orElseThrow();
        assertThat(result.helperId()).isEqualTo(helper);
        assertThat(result.helperLatitude()).isNull();
        assertThat(result.helperLongitude()).isNull();
        assertThat(result.lastLocationAt()).isNull();
    }
    @Test void nonexistentBookingReturnsEmpty() {
        assertThat(bookings.getTracking(Long.MAX_VALUE,customer)).isEmpty();
    }
    @Test void anotherCustomerCannotReadTracking() {
        long other=AdminTestSupport.createCustomerUser(jdbc,"ACTIVE");
        assertThat(bookings.getTracking(booking(helper),other)).isEmpty();
    }
}
