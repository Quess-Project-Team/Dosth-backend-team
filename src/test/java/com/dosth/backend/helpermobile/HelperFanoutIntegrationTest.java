package com.dosth.backend.helpermobile;

import com.dosth.backend.service.*;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperFanoutIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        HelperWorkflowTestMigrations.configure(r,HelperWorkflowTestMigrations.SCHEMA+"_fanout");
        r.add("spring.flyway.locations",()->"classpath:db/migration");
        r.add("helper.workflows.fanout.enabled",()->true);r.add("helper.workflows.fanout.page-size",()->2);
        r.add("helper.workflows.offer-timeout",()->"30s");r.add("helper.workflows.max-attempts",()->5);
    }
    @Autowired JdbcTemplate jdbc;@Autowired HelperDispatchService dispatch;@Autowired HelperFanoutService fanout;
    @Autowired HelperMobileService mobile;@Autowired HelperMobilePresenceStore presence;@Autowired HelperJobService jobs;
    @Autowired LocalKycDocumentStorage storage;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    long customer,category,booking;
    final List<Long> helpers=new ArrayList<>();final List<String> files=new ArrayList<>();
    @BeforeEach void fixture(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        customer=user("CUSTOMER");category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"fanout-"+UUID.randomUUID());booking=booking();
    }
    @AfterEach void cleanup(){for(long id:helpers)presence.offline(id);for(String file:files)storage.delete(file);}
    long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"fan-"+UUID.randomUUID().toString().substring(0,12),role);}
    long booking(){return jdbc.queryForObject("""
        INSERT INTO bookings(customer_id,category_id,booking_type,address_text,service_location,estimated_hours,
            hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
        VALUES (?,?,'INSTANT','Isolated fan-out',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
        """,Long.class,customer,category);}
    JwtAuthenticationToken auth(long id,String role){return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256").subject(Long.toString(id)).expiresAt(Instant.now().plusSeconds(600)).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));}
    long helper()throws Exception{
        long id=user("HELPER");helpers.add(id);
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Fanout Helper','APPROVED')",id);
        jdbc.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",id,category);
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')",id);
        var bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB),"png",bytes);
        for(var type:KycDocumentType.values()){
            String key=storage.newKey(id,type,"png");files.add(key);storage.write(key,bytes.toByteArray());
            jdbc.update("""
                INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                """,id,type.name(),key,bytes.size(),KycUploadValidator.hash(bytes.toByteArray()));
        }
        mobile.setAvailability(auth(id,"HELPER"),new AvailabilityRequest(true));mobile.updateLocation(auth(id,"HELPER"),new LocationRequest(20d,85d,5d,Instant.now()));return id;
    }
    void openRound(){dispatch.dispatch(booking);int pages=0;while(fanout.preparing(booking)){fanout.page(booking);assertThat(++pages).isLessThan(100);}}
    @Test void everyEligibleHelperGetsACommonWindowAcrossBoundedPages()throws Exception{
        for(int n=0;n<7;n++)helper();
        dispatch.dispatch(booking);fanout.page(booking);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,booking)).isEqualTo(2);
        assertThat(dispatch.offers(auth(helpers.getFirst(),"HELPER"),0,20).content()).isEmpty();
        while(fanout.preparing(booking))fanout.page(booking);
        assertThat(jdbc.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",Long.class,booking)).containsExactlyInAnyOrderElementsOf(helpers);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT expires_at) FROM helper_job_offers WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        for(int n=0;n<6;n++)fanout.notifyPage(booking);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.request'",Integer.class,booking)).isEqualTo(7);
        for(long h:helpers)assertThat(dispatch.offers(auth(h,"HELPER"),0,1,true).content()).hasSize(1);
        assertThat(meters.get("helper.dispatch.latency").tag("stage","OFFERS_READY").timer().count()).isPositive();
        assertThat(meters.get("helper.dispatch.candidates").tag("reason","selected").counter().count()).isGreaterThanOrEqualTo(7);
    }
    @ParameterizedTest @ValueSource(ints={2,10,32})
    void concurrentAcceptanceCommitsOneAssignmentReservationAndWinner(int count)throws Exception{
        for(int n=0;n<count;n++)helper();openRound();
        try(var pool=Executors.newFixedThreadPool(count)){
            var go=new CountDownLatch(1);List<Future<Boolean>> results=new ArrayList<>();
            for(long h:helpers)results.add(pool.submit(()->{go.await();try{dispatch.accept(auth(h,"HELPER"),booking);return true;}catch(com.dosth.backend.common.exception.ApiException e){return false;}}));
            go.countDown();int winners=0;for(var result:results)if(result.get(30,TimeUnit.SECONDS))winners++;
            assertThat(winners).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='ACCEPTED'",Integer.class,booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='WITHDRAWN'",Integer.class,booking)).isEqualTo(count-1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,booking)).isEqualTo(1);
        fanout.page(booking);fanout.notifyPage(booking);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN'",Integer.class,booking)).isZero();
    }
    @Test void cancellationDuringFanoutPreventsDelayedWorkFromCreatingOffers()throws Exception{
        for(int n=0;n<5;n++)helper();dispatch.dispatch(booking);fanout.page(booking);
        jobs.cancel(auth(customer,"CUSTOMER"),booking,"Cancel while preparing");fanout.page(booking);fanout.notifyPage(booking);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,booking)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,booking)).isZero();
    }
}
