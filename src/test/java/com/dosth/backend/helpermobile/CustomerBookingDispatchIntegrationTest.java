package com.dosth.backend.helpermobile;

import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingCreateRequest;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** Real creation -> committed outbox -> RabbitMQ -> offers; recovery is deliberately deferred. */
@SpringBootTest
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class CustomerBookingDispatchIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        HelperWorkflowTestMigrations.configureCurrent(r,HelperWorkflowTestMigrations.SCHEMA+"_initial");
        r.add("helper.workflows.automatic-dispatch",()->true);
        r.add("helper.workflows.recovery-delay-ms",()->3600000);
        r.add("helper.messaging.enabled",()->true);
        r.add("helper.messaging.namespace",()->"dosth.helper-mobile.test_initial_"+HelperWorkflowTestMigrations.SCHEMA);
        r.add("helper.messaging.poll-initial-delay-ms",()->100);
        r.add("helper.messaging.poll-delay-ms",()->100);
        r.add("helper.messaging.push-delay-ms",()->3600000);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerBookingService bookings;
    @Autowired HelperAuthService registration;
    @Autowired KycApplicationService applications;
    @Autowired KycDocumentService documents;
    @Autowired KycSubmissionService submissions;
    @Autowired KycReviewService reviews;
    @Autowired HelperMobileService mobile;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired com.dosth.backend.storage.LocalKycDocumentStorage storage;
    @Autowired PlatformTransactionManager transactions;
    long customer,category;
    final List<Long> helpers=new ArrayList<>();
    @BeforeEach void fixture(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        customer=user("CUSTOMER");category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"initial-"+UUID.randomUUID());
    }
    @AfterEach void removeOwnedPresenceAndFiles(){
        for(long h:helpers){presence.offline(h);for(String key:jdbc.queryForList("SELECT object_key FROM kyc_documents WHERE helper_id=?",String.class,h))storage.delete(key);}
    }
    @AfterAll static void closeTopology(@Autowired HelperBroker broker){broker.deleteTestTopology();}
    long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"initial-"+UUID.randomUUID().toString().substring(0,12),role);}
    JwtAuthenticationToken auth(long id,String role){return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256").subject(Long.toString(id)).expiresAt(Instant.now().plusSeconds(600)).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));}
    long onboard(){
        String suffix=UUID.randomUUID().toString().replace("-", "").substring(0,10);
        String phone="9"+String.format(Locale.ROOT,"%09d",new java.security.SecureRandom().nextInt(1_000_000_000));
        long h=registration.register(new HelperRegisterRequest("initial"+suffix,"Synthetic Registered Helper",phone,"Synthetic!Pass92")).userId();helpers.add(h);
        var a=auth(h,"HELPER");
        applications.save(a,new KycDraftPatchRequest(0,Map.of("full_legal_name","Synthetic Legal Name","date_of_birth","1995-01-01","address_line1","Synthetic test street","city","Test City","state","Test State","pin_code","751001")));
        applications.saveCategories(a,new KycCategorySelectionRequest(applications.own(a).version(),List.of(category)));
        try{var bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB),"png",bytes);
            for(var type:KycDocumentType.values())documents.upload(a,type,applications.own(a).version(),new org.springframework.mock.web.MockMultipartFile("file","synthetic.png","image/png",bytes.toByteArray()));
        }catch(Exception e){throw new IllegalStateException(e);}
        var submitted=submissions.submit(a,applications.own(a).version());var admin=auth(user("ADMIN"),"ADMIN");
        var review=reviews.start(admin,h,new KycReviewRequest(submitted.version(),submitted.submissionNumber()));
        reviews.decide(admin,h,new KycDecisionRequest(review.version(),review.submissionNumber(),"APPROVED",null,
            review.documents().stream().map(d->new KycDecisionRequest.DocumentDecision(d.documentId(),com.dosth.backend.entity.KycDocumentStatus.APPROVED,null)).toList(),List.of()));
        mobile.setAvailability(a,new AvailabilityRequest(true));mobile.updateLocation(a,new LocationRequest(20d,85d,5d,Instant.now()));
        return h;
    }
    CustomerBookingCreateRequest request(OffsetDateTime scheduled){return new CustomerBookingCreateRequest(category,List.of(),"Isolated dispatch fixture",new BigDecimal("20"),new BigDecimal("85"),scheduled,BigDecimal.ONE,null);}
    @Test void existingAndNewlyApprovedHelpersReceiveOffersFromActualCreation(){
        long existing=onboard();long newlyApproved=onboard();
        var created=bookings.createBooking(customer,request(null));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(()->assertThat(jdbc.queryForList(
            "SELECT helper_id FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Long.class,created.id())).containsExactlyInAnyOrder(existing,newlyApproved));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,created.id())).isEqualTo(1);
    }
    @Test void rollbackLeavesNeitherBookingNorDispatchIntent(){
        long[] id={0};
        new TransactionTemplate(transactions).executeWithoutResult(tx->{id[0]=bookings.createBooking(customer,request(null)).id();tx.setRollbackOnly();});
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE id=?",Integer.class,id[0])).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?",Integer.class,id[0])).isZero();
    }
    @Test void scheduledCreationPersistsFutureLeadTimeWithoutEarlyOffers(){
        var created=bookings.createBooking(customer,request(OffsetDateTime.now().plusDays(2)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='dispatch.work' AND available_at>now()+interval '23 hours'",Integer.class,created.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,created.id())).isZero();
    }
}
