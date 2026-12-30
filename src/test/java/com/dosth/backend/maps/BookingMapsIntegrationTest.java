package com.dosth.backend.maps;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.dto.MapsDtos.RoadRoute;
import com.dosth.backend.service.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Actual transaction proxies, PostgreSQL/PostGIS and dedicated Redis; provider always mocked. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class BookingMapsIntegrationTest {
    static final String SCHEMA="maps_"+UUID.randomUUID().toString().replace("-","");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))throw new IllegalStateException("Dedicated test database required");
        r.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA+",public");r.add("spring.flyway.schemas",()->SCHEMA);r.add("spring.flyway.default-schema",()->SCHEMA);
        r.add("spring.flyway.init-sqls",()->List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("spring.data.redis.database",()->15);r.add("helper.mobile.redis-key-prefix",()->"dosth:helper-mobile:test:"+SCHEMA+":");
        r.add("helper.workflows.enabled",()->false);r.add("google.maps.enabled",()->false);
    }
    @Autowired BookingRouteService routes;
    @Autowired BookingRouteSnapshotService snapshots;
    @Autowired MapsService maps;
    @Autowired JdbcTemplate jdbc;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean GoogleMapsClient google;
    long customer,helper,other,booking;
    @BeforeEach void seed(){
        assertTrue(jdbc.queryForObject("SELECT current_database()",String.class).startsWith("dosth_helper_mobile_test_"));
        customer=user("CUSTOMER");helper=helper();other=helper();long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"maps-"+UUID.randomUUID());
        booking=jdbc.queryForObject("INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount) VALUES (?,?,?,'INSTANT','ASSIGNED','Synthetic Maps fixture',ST_SetSRID(ST_MakePoint(85.01,20.01),4326)::geography,2,300,1,10,600) RETURNING id",Long.class,customer,helper,category);
        var now=Instant.now();presence.online(helper,now);presence.location(helper,new LocationRequest(20.,85.,10.,now),now);
    }
    @AfterEach void ownRedisCleanup(){presence.offline(helper);presence.offline(other);}
    long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"maps-"+UUID.randomUUID().toString().substring(0,15),role);}
    long helper(){long id=user("HELPER");jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Maps Helper','APPROVED')",id);return id;}
    Authentication auth(long id,String role){return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256").subject(Long.toString(id)).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));}
    @Test void realTransactionsReleaseParticipantAndBookingLocksBeforeProvider(){
        when(google.route(anyLong(),any(),any())).thenAnswer(i->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            new TransactionTemplate(manager).execute(status->{jdbc.execute("SET LOCAL lock_timeout='500ms'");jdbc.queryForList("SELECT id FROM users WHERE id IN (?,?) FOR UPDATE",customer,helper);jdbc.queryForList("SELECT id FROM bookings WHERE id=? FOR UPDATE",booking);return null;});
            return new RoadRoute(2000,300,"synthetic-polyline");
        });
        assertEquals("GOOGLE",routes.route(auth(customer,"CUSTOMER"),booking).provider());
    }
    @Test void actualCallerTransactionRejectedBeforeNetwork(){new TransactionTemplate(manager).execute(status->{assertThrows(ApiException.class,()->routes.route(auth(customer,"CUSTOMER"),booking));assertThrows(ApiException.class,()->maps.geocode(auth(customer,"CUSTOMER"),"Synthetic"));verifyNoInteractions(google);return null;});}
    @Test void postgisFallbackHasNoEta(){when(google.route(anyLong(),any(),any())).thenThrow(new MapsProviderException(MapsProviderException.Reason.FEATURE_DISABLED));var r=routes.route(auth(customer,"CUSTOMER"),booking);assertEquals("POSTGIS",r.provider());assertTrue(r.distanceMeters()>1000);assertTrue(r.distanceMeters()<2000);assertNull(r.durationSeconds());assertNull(r.encodedPolyline());}
    @Test void realGenerationChangeDiscardsRoute(){when(google.route(anyLong(),any(),any())).thenAnswer(i->{jdbc.update("UPDATE bookings SET assignment_generation=assignment_generation+1 WHERE id=?",booking);return new RoadRoute(2000,300,"synthetic");});assertEquals("ASSIGNMENT_CHANGED",assertThrows(ApiException.class,()->routes.route(auth(customer,"CUSTOMER"),booking)).getCode());}
    @Test void formerHelperCannotReadBeforeOrAfterReassignment(){assertThrows(ApiException.class,()->routes.route(auth(other,"HELPER"),booking));verifyNoInteractions(google);when(google.route(anyLong(),any(),any())).thenAnswer(i->{jdbc.update("UPDATE bookings SET helper_id=?,assignment_generation=assignment_generation+1 WHERE id=?",other,booking);return new RoadRoute(2000,300,"synthetic");});assertThrows(ApiException.class,()->routes.route(auth(helper,"HELPER"),booking));}
    @Test void cancellationDuringProviderDiscardsRoute(){when(google.route(anyLong(),any(),any())).thenAnswer(i->{jdbc.update("UPDATE bookings SET status='CANCELLED' WHERE id=?",booking);return new RoadRoute(2000,300,"synthetic");});assertThrows(ApiException.class,()->routes.route(auth(customer,"CUSTOMER"),booking));}
    @Test void staleLocationNeverInvokesGoogle(){var now=Instant.now();presence.offline(helper);presence.online(helper,now);presence.location(helper,new LocationRequest(20.,85.,10.,now.minusSeconds(120)),now);assertEquals("STALE_LOCATION",assertThrows(ApiException.class,()->routes.route(auth(customer,"CUSTOMER"),booking)).getCode());verifyNoInteractions(google);}
    @Test void inactiveOwnerAndUnapprovedHelperDenied(){jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",customer);assertThrows(ApiException.class,()->routes.route(auth(customer,"CUSTOMER"),booking));jdbc.update("UPDATE helper_profiles SET approval_status='PENDING_APPROVAL' WHERE user_id=?",helper);assertThrows(ApiException.class,()->routes.route(auth(helper,"HELPER"),booking));verifyNoInteractions(google);}
}
