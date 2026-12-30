package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.*;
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
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real isolated PostgreSQL/PostGIS and Redis; bookings are seeded, not Customer booking API calls. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperWorkflowIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){HelperWorkflowTestMigrations.configureCurrent(r,HelperWorkflowTestMigrations.SCHEMA);}
    @Autowired JdbcTemplate jdbc;
    @Autowired HelperMobileService mobile;
    @Autowired HelperNearbyService nearby;
    @Autowired HelperDispatchService dispatch;
    @Autowired HelperSchedulingService schedules;
    @Autowired HelperJobService jobs;
    @Autowired HelperOvertimeService overtime;
    @Autowired HelperFeedbackService feedback;
    @Autowired HelperDeviceService devices;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired LocalKycDocumentStorage storage;
    @Autowired StringRedisTemplate redis;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;
    @Autowired JwtDecoder decoder;
    @Autowired org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter converter;
    @Autowired HelperAuthService helperAuth;
    @Autowired KycApplicationService applications;
    @Autowired KycDocumentService documents;
    @Autowired KycSubmissionService submissions;
    @Autowired KycReviewService reviews;
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired org.flywaydb.core.Flyway flyway;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.app-audience}") String audience;
    List<Long> helpers=new ArrayList<>();List<String> files=new ArrayList<>();
    long category,customer;
    @BeforeEach void fixtures(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        assertThat(jdbc.queryForObject("SELECT current_schema()",String.class)).isEqualTo(HelperWorkflowTestMigrations.SCHEMA);
        category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"Synthetic-"+UUID.randomUUID());
        customer=user("CUSTOMER");
    }
    @AfterEach void ephemeralCleanup(){for(long h:helpers)presence.offline(h);for(String f:files)storage.delete(f);var keys=redis.keys("dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:*");if(keys!=null&&!keys.isEmpty())redis.delete(keys);}
    @Test void exactV1ThroughV8MigrateWithoutPaymentDuplication(){
        String historicalSchema="helper_v8_"+UUID.randomUUID().toString().replace("-","");
        var historical=org.flywaydb.core.Flyway.configure().dataSource(dataSource).schemas(historicalSchema)
            .defaultSchema(historicalSchema).locations("classpath:db/migration").target("8").load();
        assertThat(historical.migrate().migrationsExecuted).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM "+historicalSchema+".flyway_schema_history WHERE success AND version IS NOT NULL",Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema=? AND table_name IN ('ledger_entries','payment_webhook_events')",Integer.class,historicalSchema)).isEqualTo(2);
        historical.validate();
        assertThat(historical.migrate().migrationsExecuted).isZero();
    }
    @Test void activeV7MatchesVerifiedPaymentPrAndV8IsRegisteredOnce()throws Exception{
        String filename="V7__create_payments_and_ledger_schema.sql";
        var process=new ProcessBuilder("git","show",HelperWorkflowTestMigrations.PAYMENT_COMMIT+":src/main/resources/db/migration/"+filename).start();
        byte[] verified=process.getInputStream().readAllBytes();assertThat(process.waitFor()).isZero();
        // Git may check SQL out with CRLF on Windows; Flyway's logical content must remain identical.
        String source=java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/db/migration",filename)).replace("\r\n","\n");
        assertThat(source).isEqualTo(new String(verified,java.nio.charset.StandardCharsets.UTF_8).replace("\r\n","\n"));
        var activeV8=java.nio.file.Path.of("src/main/resources/db/migration/V8__add_helper_mobile_workflows.sql");
        assertThat(activeV8).exists();
        assertThat(java.nio.file.Path.of("src/main/resources/db/helper-mobile-review/V8__add_helper_mobile_workflows.sql")).doesNotExist();
        var resources=Collections.list(getClass().getClassLoader().getResources("db/migration/V8__add_helper_mobile_workflows.sql"));
        assertThat(resources).hasSize(1);
        try(var resource=resources.getFirst().openStream()){
            assertThat(resource.readAllBytes()).isEqualTo(java.nio.file.Files.readAllBytes(activeV8));
        }
    }
    @Test void parallelStartAndCompletionRetriesProduceOneTimelineAndOneBill()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);var code=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        assertThat(race(()->jobs.start(auth(h,"HELPER"),b,code.code()),()->jobs.start(auth(h,"HELPER"),b,code.code()))).containsExactly(true,true);
        assertThat(race(()->jobs.complete(auth(h,"HELPER"),b),()->jobs.complete(auth(h,"HELPER"),b))).containsExactly(true,true);
        for(String type:List.of("job.started","job.completed"))assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type=?",Integer.class,b,type)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
    }
    @Test void committedAccountDeactivationWinsAgainstWaitingAcceptance()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch locked=new CountDownLatch(1),release=new CountDownLatch(1);
        try{
            var deactivated=pool.submit(()->new TransactionTemplate(transactions).execute(tx->{
                jdbc.update("UPDATE users SET status='DEACTIVATED' WHERE id=?",h);locked.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Test release timed out");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            var acceptance=pool.submit(()->{try{dispatch.accept(auth(h,"HELPER"),b);return true;}catch(ApiException denied){return false;}});
            release.countDown();assertThat(deactivated.get(10,TimeUnit.SECONDS)).isTrue();assertThat(acceptance.get(10,TimeUnit.SECONDS)).isFalse();
            assertThat(jdbc.queryForObject("SELECT helper_id FROM bookings WHERE id=?",Long.class,b)).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=?",Integer.class,b)).isZero();
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void upgradingVerifiedV7PreservesPreexistingRowsAndAddsOnlyHelperWorkflowSchema()throws Exception{
        String schema="helper_upgrade_"+UUID.randomUUID().toString().replace("-","");
        var baseline=org.flywaydb.core.Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
            .locations("classpath:db/migration").target("7").load();
        baseline.migrate();
        jdbc.update("INSERT INTO "+schema+".users(phone,role) VALUES ('synthetic-upgrade','CUSTOMER')");
        var upgraded=org.flywaydb.core.Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
            .locations("classpath:db/migration").target("8").load();
        assertThat(Arrays.stream(upgraded.info().pending()).map(info->info.getVersion().getVersion())).containsExactly("8");
        assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);
        upgraded.validate();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM "+schema+".users WHERE phone='synthetic-upgrade'",Integer.class)).isEqualTo(1);
        assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema=? AND table_name IN ('ledger_entries','payment_webhook_events')",Integer.class,schema)).isEqualTo(2);
        assertThat(upgraded.migrate().migrationsExecuted).isZero();
    }
    @Test void actualHelperAuthenticationAndKycApprovalConnectToSeededBookingLifecycle()throws Exception{
        String username="wf"+UUID.randomUUID().toString().replace("-","").substring(0,18),password="Synthetic!Pass92";
        String phone="9"+String.format(Locale.ROOT,"%09d",new java.security.SecureRandom().nextInt(1_000_000_000));
        long h=helperAuth.register(new com.dosth.backend.dto.HelperRegisterRequest(username,"Synthetic Registered Helper",phone,password)).userId();helpers.add(h);
        var login=helperAuth.login(new com.dosth.backend.dto.UserLoginRequest(username,password));
        var actor=converter.convert(decoder.decode(login.accessToken()));
        assertThatThrownBy(()->mobile.setAvailability(actor,new AvailabilityRequest(true))).isInstanceOf(ApiException.class);
        applications.save(actor,new com.dosth.backend.dto.KycDraftPatchRequest(0,Map.of("full_legal_name","Synthetic Legal Name","date_of_birth","1995-01-01","address_line1","Synthetic test street","city","Test City","state","Test State","pin_code","751001")));
        applications.saveCategories(actor,new com.dosth.backend.dto.KycCategorySelectionRequest(applications.own(actor).version(),List.of(category)));
        var bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB),"png",bytes);
        for(var type:KycDocumentType.values())documents.upload(actor,type,applications.own(actor).version(),new org.springframework.mock.web.MockMultipartFile("file","synthetic.png","image/png",bytes.toByteArray()));
        files.addAll(jdbc.query("SELECT object_key FROM kyc_documents WHERE helper_id=?",(r,n)->r.getString(1),h));
        var submitted=submissions.submit(actor,applications.own(actor).version());
        var admin=auth(user("ADMIN"),"ADMIN");var review=reviews.start(admin,h,new com.dosth.backend.dto.KycReviewRequest(submitted.version(),submitted.submissionNumber()));
        reviews.decide(admin,h,new com.dosth.backend.dto.KycDecisionRequest(review.version(),review.submissionNumber(),"APPROVED",null,review.documents().stream().map(d->new com.dosth.backend.dto.KycDecisionRequest.DocumentDecision(d.documentId(),com.dosth.backend.entity.KycDocumentStatus.APPROVED,null)).toList(),List.of()));
        mobile.setAvailability(actor,new AvailabilityRequest(true));mobile.updateLocation(actor,new LocationRequest(20d,85d,5d,Instant.now()));
        long b=booking(null);dispatch.request(b);dispatch.dispatch(b);assertThat(dispatch.offers(actor,0,20).content()).extracting(Offer::bookingId).contains(b);
        dispatch.accept(actor,b);jobs.enRoute(actor,b);jobs.arrived(actor,b);var otp=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);jobs.start(actor,b,otp.code());jobs.complete(actor,b);
        if(context.containsBean("billService")){
            Object bill=context.getBean("billService");bill.getClass().getMethod("getOrCreateBill",Long.class).invoke(bill,Long.valueOf(b));
            assertThat(jdbc.queryForObject("SELECT actual_minutes FROM billing_records WHERE booking_id=?",Integer.class,b)).isZero();
            mvc.perform(get("/api/v1/bookings/"+b+"/bill").header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk());
            mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk()).andExpect(jsonPath("$.totalEarned").value(0));
            verifyMockPaymentAndLedger(b,h);
        }
    }
    private void verifyMockPaymentAndLedger(long b,long h)throws Exception{
        var json=context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
        var result=mvc.perform(post("/api/v1/payments/order").header("Authorization","Bearer "+token(customer,"CUSTOMER")).contentType("application/json").content("{\"bookingId\":"+b+"}"))
            .andExpect(status().isCreated()).andReturn();
        var order=json.readTree(result.getResponse().getContentAsString());
        String eventId="evt_helper_"+UUID.randomUUID();
        byte[] payload=json.writeValueAsBytes(Map.of("event","payment.captured","payload",Map.of("payment",Map.of("entity",Map.of("id","pay_helper_"+UUID.randomUUID(),"order_id",order.get("orderId").asText(),"amount",order.get("amountPaise").asLong(),"currency","INR","status","captured","method","upi","fee",0,"tax",0)))));
        String secret=context.getEnvironment().getRequiredProperty("payment.mock.webhook-secret");
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        String signature=HexFormat.of().formatHex(mac.doFinal(payload));
        for(int n=0;n<2;n++)mvc.perform(post("/api/v1/payments/webhook").contentType("application/json").header("X-Razorpay-Signature",signature).header("X-Razorpay-Event-Id",eventId).content(payload)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,b)).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE booking_id=? AND entry_type='HELPER_EARNING'",Integer.class,b)).isEqualTo(1);
        var earnings=jdbc.queryForObject("SELECT amount FROM ledger_entries WHERE booking_id=? AND entry_type='HELPER_EARNING'",java.math.BigDecimal.class,b);
        mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalEarned").value(earnings.doubleValue())).andExpect(jsonPath("$.totalJobs").value(1));
    }
    @Test void matchingRequiresCategoryKycOnlineFreshLocationAndActualRadius(){
        long close=helper(20,85),far=helper(20,86),offline=helper(20,85.001),stale=helper(20,85.002);
        presence.offline(offline);
        redis.opsForHash().put("dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":presence:"+stale,"captured_at",Long.toString(Instant.now().minusSeconds(120).toEpochMilli()));
        assertThat(nearby.search(category,20,85,1000,10,Set.of())).extracting(HelperNearbyService.Candidate::helperId).containsExactly(close);
        assertThat(nearby.search(category,20,85,1000,10,Set.of(close))).isEmpty();
    }
    @Test void onlyOneEarningsMappingExistsWithStandaloneOrCanonicalPaymentController(){
        var handlers=mappings.getHandlerMethods().entrySet().stream().filter(e->e.getKey().getPatternValues().contains("/api/v1/helpers/me/earnings")).toList();
        assertThat(handlers).hasSize(1);
        String expected=org.springframework.util.ClassUtils.isPresent("com.dosth.backend.Controller.HelperEarningsController",getClass().getClassLoader())?"HelperEarningsController":"HelperCalculatedEarningsController";
        assertThat(handlers.getFirst().getValue().getBeanType().getSimpleName()).isEqualTo(expected);
    }
    @Test void standaloneAndCanonicalEarningsRejectStaleSuspendedHelperTokens()throws Exception{
        long h=helper(20,85);String access=token(h,"HELPER");
        mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer "+access)).andExpect(status().isOk());
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",h);
        mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer "+access)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?",h);
        jdbc.update("UPDATE helper_profiles SET approval_status='SUSPENDED' WHERE user_id=?",h);
        mvc.perform(get("/api/v1/helpers/me/earnings").header("Authorization","Bearer "+access)).andExpect(status().isForbidden());
    }
    @Test void offersRejectAndTimeoutRetryAreDurableAndIdempotent(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        assertThat(dispatch.offers(auth(h,"HELPER"),0,20).content()).hasSize(1);
        dispatch.reject(auth(h,"HELPER"),b);dispatch.reject(auth(h,"HELPER"),b);
        dispatch.timeout(b);dispatch.timeout(b);dispatch.dispatch(b);dispatch.timeout(b);dispatch.dispatch(b);dispatch.timeout(b);dispatch.dispatch(b);
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,b)).isEqualTo("NO_HELPER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,b)).isEqualTo(3);
    }
    @Test void simultaneousHelpersCannotWinTheSameBooking()throws Exception{
        long a=helper(20,85),z=helper(20,85.001),b=booking(null);dispatch.dispatch(b);
        var outcomes=race(()->dispatch.accept(auth(a,"HELPER"),b),()->dispatch.accept(auth(z,"HELPER"),b));
        assertThat(outcomes.stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='ACCEPTED'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='WITHDRAWN'",Integer.class,b)).isEqualTo(1);
        long winner=jdbc.queryForObject("SELECT helper_id FROM bookings WHERE id=?",Long.class,b);
        assertThat(jdbc.query("""
            SELECT (payload->>'recipient_user_id')::bigint FROM outbox
            WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.assigned'
            """,(r,n)->r.getLong(1),b)).containsExactlyInAnyOrder(customer,winner);
    }
    @Test void acceptancePersistsAssignmentEventsForCustomerAndWinningHelper(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        assertThat(dispatch.accept(auth(h,"HELPER"),b).helperId()).isEqualTo(h);
        var recipients=jdbc.query("""
            SELECT (payload->>'recipient_user_id')::bigint FROM outbox
            WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.assigned'
            """,(r,n)->r.getLong(1),b);
        assertThat(recipients).containsExactlyInAnyOrder(customer,h);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE'
            AND aggregate_id=? AND event_type='booking.assigned' AND (payload->>'booking_id')::bigint=?
            """,Integer.class,b,b)).isEqualTo(2);
    }
    @Test void concurrentAcceptanceRetriesDoNotDuplicateEitherAssignmentEvent()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        var outcomes=race(()->dispatch.accept(auth(h,"HELPER"),b),()->dispatch.accept(auth(h,"HELPER"),b));
        assertThat(outcomes).containsExactly(true,true);
        dispatch.accept(auth(h,"HELPER"),b);
        assertThat(jdbc.query("""
            SELECT (payload->>'recipient_user_id')::bigint FROM outbox
            WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.assigned'
            """,(r,n)->r.getLong(1),b)).containsExactlyInAnyOrder(customer,h);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.assigned'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?
            AND event_type='booking.assigned' AND payload-'booking_id'-'recipient_user_id'<>'{}'::jsonb
            """,Integer.class,b)).isZero();
    }
    @Test void assignmentRollbackRemovesBothEventsAndAllowsCleanRetry(){
        long h=helper(20,85),other=helper(20,85.001),b=booking(null);dispatch.dispatch(b);
        String assignedEvents="SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.assigned'";
        assertThatThrownBy(()->new TransactionTemplate(transactions).execute(tx->{
            dispatch.accept(auth(h,"HELPER"),b);
            assertThat(jdbc.queryForObject(assignedEvents,Integer.class,b)).isEqualTo(2);
            // A different connection must not observe assignment events before the business transaction commits.
            assertThat(CompletableFuture.supplyAsync(()->jdbc.queryForObject(assignedEvents,Integer.class,b))
                .orTimeout(5,TimeUnit.SECONDS).join()).isZero();
            throw new IllegalStateException("Synthetic failure after assignment");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Synthetic failure after assignment");

        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,b)).isEqualTo("SEARCHING");
        assertThat(jdbc.queryForObject("SELECT helper_id IS NULL FROM bookings WHERE id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,b)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.assigned'",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='BOOKING' AND entity_id=? AND action='HELPER_booking.assigned'",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject(assignedEvents,Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='dispatch.withdrawn'",Integer.class,b)).isZero();

        dispatch.accept(auth(h,"HELPER"),b);
        assertThat(jdbc.queryForObject(assignedEvents,Integer.class,b)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",String.class,b,other)).isEqualTo("WITHDRAWN");
    }
    @Test void offersExposeTasksCanonicalEstimateAndExpiryWithoutPrematureBillsOrExactLocation()throws Exception{
        long h=helper(20,85),b=booking(null);
        long task=jdbc.queryForObject("INSERT INTO tasks(category_id,name) VALUES (?,'Synthetic task') RETURNING id",Long.class,category);
        jdbc.update("INSERT INTO booking_items(booking_id,task_id,quantity,estimated_hours,estimated_price_snapshot) VALUES (?,?,2,2,600)",b,task);
        dispatch.dispatch(b);
        mvc.perform(get("/api/v1/helpers/me/job-requests").header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].booking_type").value("INSTANT"))
            .andExpect(jsonPath("$.content[0].tasks[0].quantity").value(2))
            .andExpect(jsonPath("$.content[0].price_preview.gross_amount").value(600))
            .andExpect(jsonPath("$.content[0].price_preview.basis").value("ESTIMATED_NOT_POSTED"))
            .andExpect(jsonPath("$.content[0].latitude").isEmpty()).andExpect(jsonPath("$.content[0].longitude").isEmpty())
            .andExpect(jsonPath("$.content[0].expires_in_seconds").value(org.hamcrest.Matchers.greaterThan(0)))
            .andExpect(jsonPath("$.content[0].server_time").isString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void offerDecisionsArePrivateTypedAndRejectionRetriesDoNotDuplicateDispatchWork(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        long outsider=helper(20,85);
        assertThatThrownBy(()->dispatch.accept(auth(outsider,"HELPER"),b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("JOB_OFFER_NOT_FOUND"));
        var first=dispatch.reject(auth(h,"HELPER"),b);var second=dispatch.reject(auth(h,"HELPER"),b);
        assertThat(second.respondedAt()).isEqualTo(first.respondedAt());
        assertThat(second.status()).isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.timeout'",Integer.class,b)).isEqualTo(2);
        long expired=booking(null);dispatch.dispatch(expired);
        jdbc.update("UPDATE helper_job_offers SET created_at=now()-interval '2 minutes',expires_at=now()-interval '1 second' WHERE booking_id=?",expired);
        assertThatThrownBy(()->dispatch.accept(auth(h,"HELPER"),expired)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("JOB_OFFER_EXPIRED"));
    }
    @Test void oneHelperCannotAcceptOverlappingScheduledBookings()throws Exception{
        long h=helper(20,85);Instant start=Instant.now().plusSeconds(3600);schedules.save(auth(h,"HELPER"),List.of(new Window(start.minusSeconds(600),start.plusSeconds(14400),"Asia/Kolkata")));
        long b1=booking(start),b2=booking(start);dispatch.dispatch(b1);dispatch.dispatch(b2);
        assertThat(race(()->dispatch.accept(auth(h,"HELPER"),b1),()->dispatch.accept(auth(h,"HELPER"),b2))).containsExactlyInAnyOrder(true,false);
        assertThatThrownBy(()->schedules.save(auth(h,"HELPER"),List.of())).isInstanceOf(ApiException.class);
    }
    @Test void unsetAvailabilityIsOptionalWhileAnEmptySavedScheduleMeansUnavailable()throws Exception{
        long h=helper(20,85);Instant start=Instant.now().plusSeconds(7200);long id=booking(start);
        var future=new Booking(id,customer,h,category,"Synthetic","SCHEDULED","SEARCHING","Synthetic address",20,85,
                start,java.math.BigDecimal.valueOf(2),java.math.BigDecimal.valueOf(300),null,null,0);
        assertThat(schedules.availabilityConfigured(auth(h,"HELPER"))).isFalse();
        assertThat(schedules.available(h,future,Instant.now())).isTrue();
        schedules.save(auth(h,"HELPER"),List.of());
        assertThat(schedules.availabilityConfigured(auth(h,"HELPER"))).isTrue();
        assertThat(schedules.available(h,future,Instant.now())).isFalse();
        mvc.perform(get("/api/v1/helpers/me/availability-windows").header("Authorization","Bearer "+token(h,"HELPER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.availability_configured").value(true))
                .andExpect(jsonPath("$.windows").isEmpty());
    }
    @Test void databaseConstraintRejectsOverlapEvenOutsideApplicationLocks(){
        long h=helper(20,85),a=booking(null),b=booking(null);Instant now=Instant.now();
        jdbc.update("INSERT INTO helper_booking_reservations VALUES (?,?,?,?,NULL)",a,h,at(now),at(now.plusSeconds(3600)));
        assertThatThrownBy(()->new TransactionTemplate(transactions).execute(s->{jdbc.update("INSERT INTO helper_booking_reservations VALUES (?,?,?,?,NULL)",b,h,at(now.plusSeconds(60)),at(now.plusSeconds(7200)));return null;})).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void secureOtpLifecyclePersistsActualServerTimesHistoryAndFeedback(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"123456")).isInstanceOf(ApiException.class);
        jobs.enRoute(auth(h,"HELPER"),b);jobs.arrived(auth(h,"HELPER"),b);jobs.arrived(auth(h,"HELPER"),b);
        var otp=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"0000000")).isInstanceOf(HelperJobService.OtpRejected.class);
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        Instant before=Instant.now();var started=jobs.start(auth(h,"HELPER"),b,otp.code());assertThat(started.startedAt()).isAfterOrEqualTo(before.minusMillis(1));
        assertThat(jobs.start(auth(h,"HELPER"),b,otp.code()).startedAt()).isEqualTo(started.startedAt());
        var request=overtime.request(auth(h,"HELPER"),b,30);
        assertThatThrownBy(()->overtime.request(auth(h,"HELPER"),b,30)).isInstanceOf(ApiException.class);
        assertThat(overtime.decide(auth(customer,"CUSTOMER"),b,request.id(),true).status()).isEqualTo("APPROVED");
        var completed=jobs.complete(auth(h,"HELPER"),b);assertThat(completed.status()).isEqualTo("COMPLETED");assertThat(completed.endedAt()).isAfterOrEqualTo(started.startedAt());
        assertThat(jobs.complete(auth(h,"HELPER"),b).endedAt()).isEqualTo(completed.endedAt());
        assertThat(jobs.list(auth(h,"HELPER"),0,20,"HISTORY").content()).extracting(Booking::id).contains(b);
        feedback.rate(auth(customer,"CUSTOMER"),b,new Rating(5,"Synthetic feedback"));feedback.rate(auth(h,"HELPER"),b,new Rating(4,null));
        assertThatThrownBy(()->feedback.rate(auth(customer,"CUSTOMER"),b,new Rating(5,null))).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT rating_count FROM helper_profiles WHERE user_id=?",Integer.class,h)).isEqualTo(1);
        feedback.dispute(auth(h,"HELPER"),b,"Synthetic dispute");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='job.arrived'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT actual_minutes FROM billing_records WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void completionPersistsAndRecoversCanonicalBillWithoutClaimingPaymentOrPayout()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);var code=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);jobs.start(auth(h,"HELPER"),b,code.code());
        mvc.perform(get("/api/v1/bookings/"+b+"/bill").header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk()).andExpect(jsonPath("$.billingState").value("PREVIEW_NOT_POSTED"));
        mvc.perform(post("/api/v1/bookings/"+b+"/complete").header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
            .andExpect(jsonPath("$.billing_summary.durationBasis").value("SERVER_JOB_SESSION"))
            .andExpect(jsonPath("$.billing_summary.actualMinutes").value(0)).andExpect(jsonPath("$.billing_summary.billableMinutes").value(60))
            .andExpect(jsonPath("$.billing_summary.totalAmount").value(300)).andExpect(jsonPath("$.earnings_state").value("NOT_VERIFIED_PAID"))
            .andExpect(jsonPath("$.posted_earnings.totalEarned").value(0));
        var end=jobs.details(auth(h,"HELPER"),b).endedAt();jobs.complete(auth(h,"HELPER"),b);
        assertThat(jobs.details(auth(h,"HELPER"),b).endedAt()).isEqualTo(end);
        mvc.perform(get("/api/v1/bookings/"+b).header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk()).andExpect(jsonPath("$.billing_summary.totalAmount").value(300));
    }
    @Test void pollingPreservesActiveOtpVerifierExpiryAndIssuanceBudget(){
        long h=helper(20,85),b=assignedAndArrived(h);var owner=auth(customer,"CUSTOMER");
        var first=jobs.getOrIssueStartOtp(owner,b);
        String hash=jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b);
        for(int n=0;n<8;n++){
            var current=jobs.getOrIssueStartOtp(owner,b);
            assertThat(current.code()).isEqualTo(first.code());
            assertThat(current.expiresAt()).isEqualTo(first.expiresAt());
        }
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b)).isEqualTo(hash);
        assertThat(redis.opsForValue().get("dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:issue:"+customer+":"+b)).isEqualTo("1");
        var keys=redis.keys("dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:display:"+b+":*");
        assertThat(keys).hasSize(1);
        assertThat(redis.opsForValue().get(keys.iterator().next())).isNotEqualTo(first.code());
        assertThat(redis.getExpire(keys.iterator().next())).isBetween(1L,300L);
        assertThat(jobs.start(auth(h,"HELPER"),b,first.code()).status()).isEqualTo("STARTED");
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(owner,b)).isInstanceOf(ApiException.class);
    }
    @Test void concurrentInitialPollingProducesOneActiveOtp()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);var owner=auth(customer,"CUSTOMER");
        try(var pool=Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->jobs.getOrIssueStartOtp(owner,b));
            var two=pool.submit(()->jobs.getOrIssueStartOtp(owner,b));
            assertThat(one.get(10,TimeUnit.SECONDS)).isEqualTo(two.get(10,TimeUnit.SECONDS));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
    }
    @Test void expiredOrUnavailableDisplayNeverAutomaticallyRotatesOtp(){
        long h=helper(20,85),b=assignedAndArrived(h);var owner=auth(customer,"CUSTOMER");
        jobs.getOrIssueStartOtp(owner,b);
        String hash=jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b);
        var keys=redis.keys("dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:display:"+b+":*");
        redis.delete(keys);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(owner,b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("JOB_OTP_DISPLAY_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b)).isEqualTo(hash);
        jdbc.update("UPDATE job_sessions SET otp_expires_at=now()-interval '1 second' WHERE booking_id=?",b);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(owner,b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("JOB_OTP_EXPIRED"));
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(user("CUSTOMER"),"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(h,"HELPER"),b)).isInstanceOf(ApiException.class);
    }
    @Test void otpExpiryAndAttemptBudgetSurviveFailuresAndCodeRotation(){
        long h=helper(20,85),b=assignedAndArrived(h);jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        jdbc.update("UPDATE job_sessions SET otp_expires_at=now()-interval '1 minute' WHERE booking_id=?",b);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"123456")).isInstanceOf(HelperJobService.OtpRejected.class);
        jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        for(int n=0;n<4;n++)assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"0000000")).isInstanceOf(HelperJobService.OtpRejected.class);
        assertThat(jdbc.queryForObject("SELECT otp_locked_at IS NOT NULL FROM job_sessions WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThatThrownBy(()->jobs.issueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
    }
    @Test void customerJobOtpBoundaryEnforcesOwnerDeliveryConfigurationAndTimeLimits(){
        long h=helper(20,85),b=assignedAndArrived(h);
        assertThatThrownBy(()->jobs.issueStartOtp(auth(user("CUSTOMER"),"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.deliverStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("JOB_OTP_DELIVERY_UNCONFIGURED"));
        // Arrival now creates the booking's OTP session; rejected issue/delivery calls must not change it.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        assertThatThrownBy(()->jobs.issueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(HelperJobOtpGuard.RateLimited.class);
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void startRetriesAreIdempotentAndCodesCannotStartAnotherBooking()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);var otp=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        String key="dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:start:"+h+":"+b;
        redis.opsForValue().set(key,"10",Duration.ofSeconds(60));
        mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"code\":\""+otp.code()+"\"}"))
            .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
        redis.delete(key);var started=jobs.start(auth(h,"HELPER"),b,otp.code());
        assertThat(jobs.start(auth(h,"HELPER"),b,"0000000").startedAt()).isEqualTo(started.startedAt());
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='job.started'",Integer.class,b)).isEqualTo(1);
        long other=helper(20,85),another=assignedAndArrived(other);jobs.issueStartOtp(auth(customer,"CUSTOMER"),another);
        String otherCode=otp.code().startsWith("0")?"100000":"000000";
        jdbc.update("UPDATE job_sessions SET start_otp_hash=? WHERE booking_id=?",context.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(another+":"+otherCode),another);
        assertThatThrownBy(()->jobs.start(auth(other,"HELPER"),another,otp.code())).isInstanceOf(HelperJobService.OtpRejected.class);
        assertThatThrownBy(()->jobs.start(auth(other,"HELPER"),b,otp.code())).isInstanceOf(ApiException.class);
    }
    @Test void startHttpRejectsMalformedCodesWithoutAttemptsAndPreservesLeadingZerosAndRetries()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        var json=context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
        String key="dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:start:"+h+":"+b;
        for(String code:List.of(""," ","12345","1234567"," 123456","123456 ","12 456","12345a","12345\n","\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16"))
            mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json")
                .content(json.writeValueAsString(Map.of("code",code))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        for(String body:List.of("{}","{\"code\":null}","{\"code\":123456}","{\"code\":true}"))
            mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(redis.hasKey(key)).isFalse();
        jdbc.update("UPDATE job_sessions SET start_otp_hash=? WHERE booking_id=?",context.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(b+":000042"),b);
        mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"code\":\"000043\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_OTP_REJECTED"));
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        var started=mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"code\":\"000042\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STARTED")).andExpect(header().string("Cache-Control","no-store"))
            .andReturn();
        String startedAt=json.readTree(started.getResponse().getContentAsString()).path("started_at").asText();
        mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"code\":\"000043\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.started_at").value(startedAt));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='job.started'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,b)).isNull();
    }
    @Test void directStartRejectsMatchingLegacyFiveDigitVerifierWithoutStarting(){
        long h=helper(20,85),b=assignedAndArrived(h);jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        jdbc.update("UPDATE job_sessions SET start_otp_hash=? WHERE booking_id=?",context.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(b+":01234"),b);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"01234")).isInstanceOf(HelperJobService.OtpRejected.class);
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("EN_ROUTE");
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NULL AND started_at IS NULL FROM job_sessions WHERE booking_id=?",Boolean.class,b)).isTrue();
    }
    @Test void jobStartRechecksCurrentAccountRestrictionsAfterAssignment()throws Exception{
        for(String restriction:List.of("DEACTIVATED","SUSPENDED","HELPER_SUSPENDED")){
            long h=helper(20,85),b=assignedAndArrived(h);var otp=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
            if(restriction.equals("HELPER_SUSPENDED"))jdbc.update("UPDATE helper_profiles SET approval_status='SUSPENDED' WHERE user_id=?",h);
            else jdbc.update("UPDATE users SET status=?::user_status WHERE id=?",restriction,h);
            mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"code\":\""+otp.code()+"\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(restriction.equals("DEACTIVATED")?"HELPER_ACCOUNT_DEACTIVATED":"HELPER_ACCOUNT_SUSPENDED"));
            assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
            assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NULL AND started_at IS NULL AND start_otp_hash IS NOT NULL FROM job_sessions WHERE booking_id=?",Boolean.class,b)).isTrue();
        }
    }
    @Test void concurrentWrongCodesPersistLockoutAndRegenerationCannotResetIt()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        jdbc.update("UPDATE job_sessions SET start_otp_hash=? WHERE booking_id=?",context.getBean(org.springframework.security.crypto.password.PasswordEncoder.class).encode(b+":000042"),b);
        var pool=Executors.newFixedThreadPool(6);var release=new CountDownLatch(1);
        try{
            var attempts=new ArrayList<Future<Boolean>>();
            for(int n=0;n<6;n++)attempts.add(pool.submit(()->{
                if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Test release timed out");
                try{jobs.start(auth(h,"HELPER"),b,"000043");return false;}catch(HelperJobService.OtpRejected rejected){return true;}
            }));
            release.countDown();
            for(var attempt:attempts)assertThat(attempt.get(20,TimeUnit.SECONDS)).isTrue();
        }finally{release.countDown();pool.shutdownNow();}
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT otp_locked_at IS NOT NULL AND otp_verified_at IS NULL AND started_at IS NULL FROM job_sessions WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThatThrownBy(()->jobs.issueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,b)).isEqualTo(5);
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("EN_ROUTE");
    }
    @Test void unapprovedOvertimeAndEarlyEstimatedBillsNeverBecomeCompletedActualBilling(){
        long h=helper(20,85),b=assignedAndArrived(h);var otp=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);jobs.start(auth(h,"HELPER"),b,otp.code());
        jdbc.update("UPDATE job_sessions SET started_at=now()-interval '3 hours' WHERE booking_id=?",b);
        assertThatThrownBy(()->jobs.complete(auth(h,"HELPER"),b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("BILLING_POLICY_REVIEW_REQUIRED"));
        assertThat(jobs.details(auth(h,"HELPER"),b).endedAt()).isNull();
    }
    @Test void deviceOwnershipRotationDeactivationAndTokenUniqueness(){
        long h=helper(20,85),other=helper(20,85);String installation=UUID.randomUUID().toString();
        devices.save(auth(h,"HELPER"),installation,new Device("ANDROID","synthetic-token-"+h,true));
        assertThatThrownBy(()->devices.save(auth(other,"HELPER"),installation,new Device("IOS","other",true))).isInstanceOf(ApiException.class);
        devices.save(auth(h,"HELPER"),installation,new Device("ANDROID","rotated-token-"+h,true));
        assertThatThrownBy(()->devices.save(auth(other,"HELPER"),UUID.randomUUID().toString(),new Device("IOS","rotated-token-"+h,true))).isInstanceOf(ApiException.class);
        devices.save(auth(h,"HELPER"),installation,new Device("ANDROID",null,false));
        assertThat(jdbc.queryForObject("SELECT provider_token FROM helper_notification_devices WHERE installation_id=?",String.class,installation)).isNull();
    }
    @Test void httpAuthorizationValidationAndCrossBookingPrivacy()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        mvc.perform(get("/api/v1/bookings/"+b)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/bookings/"+b).header("Authorization","Bearer "+token(user("CUSTOMER"),"CUSTOMER"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/bookings/"+b+"/accept").header("Authorization","Bearer "+token(customer,"CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/bookings/"+b).header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk()).andExpect(jsonPath("$.started_at").isEmpty());
        mvc.perform(put("/api/v1/helpers/me/availability-windows").header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content("{\"windows\":[{\"starts_at\":null,\"ends_at\":null,\"zone_id\":\"bad\"}]}" )).andExpect(status().isBadRequest());
    }
    @Test void arrivalIsRecoverableFromPersistedEventsWithoutChangingSharedStatus()throws Exception{
        long h=helper(20,85),b=assignedAndArrived(h);jobs.arrived(auth(h,"HELPER"),b);
        mvc.perform(get("/api/v1/bookings/"+b).header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(b)).andExpect(jsonPath("$.status").value("EN_ROUTE"))
            .andExpect(jsonPath("$.display_state").value("ARRIVED")).andExpect(jsonPath("$.timeline.assigned_at").isString())
            .andExpect(jsonPath("$.timeline.en_route_at").isString()).andExpect(jsonPath("$.timeline.arrived_at").isString())
            .andExpect(jsonPath("$.price_preview.basis").value("ESTIMATED_NOT_POSTED"))
            .andExpect(jsonPath("$.posted_earnings.totalEarned").value(0)).andExpect(jsonPath("$.start_otp_hash").doesNotExist());
        mvc.perform(get("/api/v1/bookings").param("state","ACTIVE").header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].display_state").value("ARRIVED"));
    }
    @Test void bookingHistoryFiltersUseOwnedCreationDatesAndValidateStatus()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jdbc.update("UPDATE bookings SET created_at='2026-11-17T18:30:00Z' WHERE id=?",b);
        mvc.perform(get("/api/v1/bookings").param("from","2026-11-18").param("to","2026-11-18").param("zone","Asia/Kolkata").param("status","ASSIGNED").header("Authorization","Bearer "+token(h,"HELPER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.dateBasis").value("BOOKING_CREATED_AT"));
        mvc.perform(get("/api/v1/bookings").param("status","PAID").header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(get("/api/v1/bookings").param("status","ARRIVED").header("Authorization","Bearer "+token(h,"HELPER"))).andExpect(status().isBadRequest());
    }
    @Test void searchingCustomerCanCancelAndAssignedCancellationRequiresPolicy(){
        long b=booking(null);assertThat(jobs.cancel(auth(customer,"CUSTOMER"),b,"Changed plans").status()).isEqualTo("CANCELLED");
        long h=helper(20,85),assigned=booking(null);dispatch.dispatch(assigned);dispatch.accept(auth(h,"HELPER"),assigned);
        assertThatThrownBy(()->jobs.cancel(auth(customer,"CUSTOMER"),assigned,"Changed plans")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("CANCELLATION_POLICY_REQUIRED"));
    }
    @Test void assignedHelperCancellationPreservesHistoryAndInvalidatesPendingWork(){
        long h=helper(20,85),other=helper(20,85.001),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jdbc.update("INSERT INTO helper_overtime_requests(booking_id,helper_id,additional_minutes,status,expires_at) VALUES (?,?,30,'PENDING',?)",b,h,at(Instant.now().plusSeconds(300)));

        var cancelled=jobs.cancel(auth(h,"HELPER"),b,"  Unable to attend  ");
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(cancelled.helperId()).isEqualTo(h);
        assertThat(jdbc.queryForObject("SELECT cancelled_by FROM cancellations WHERE booking_id=?",Long.class,b)).isEqualTo(h);
        assertThat(jdbc.queryForObject("SELECT reason FROM cancellations WHERE booking_id=?",String.class,b)).isEqualTo("Unable to attend");
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM cancellations WHERE booking_id=?",java.math.BigDecimal.class,b)).isZero();
        var released=jdbc.queryForObject("SELECT released_at FROM helper_booking_reservations WHERE booking_id=?",OffsetDateTime.class,b);
        assertThat(released).isNotNull();
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",String.class,b,h)).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",String.class,b,other)).isEqualTo("WITHDRAWN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT status='CANCELLED' AND decided_at IS NOT NULL FROM helper_overtime_requests WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jobs.details(auth(customer,"CUSTOMER"),b).helperId()).isEqualTo(h);
        assertThat(jobs.list(auth(h,"HELPER"),0,20,"HISTORY").content()).extracting(Booking::id).contains(b);
        assertThat(jdbc.query("""
            SELECT (payload->>'recipient_user_id')::bigint FROM outbox WHERE aggregate_type='HELPER_MOBILE'
            AND aggregate_id=? AND event_type='booking.cancelled'
            """,(r,n)->r.getLong(1),b)).containsExactlyInAnyOrder(customer,h);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='BOOKING' AND entity_id=? AND actor_user_id=? AND action='HELPER_booking.cancelled'",Integer.class,b,h)).isEqualTo(1);

        jobs.cancel(auth(h,"HELPER"),b,"Retry");jobs.cancel(auth(customer,"CUSTOMER"),b,"Retry");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.cancelled'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.cancelled'",Integer.class,b)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT released_at FROM helper_booking_reservations WHERE booking_id=?",OffsetDateTime.class,b)).isEqualTo(released);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.assigned'",Integer.class,b)).isEqualTo(2);
        assertThatThrownBy(()->dispatch.accept(auth(h,"HELPER"),b)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"0000000")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.issueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT (SELECT count(*) FROM payments WHERE booking_id=?)+(SELECT count(*) FROM billing_records WHERE booking_id=?)+(SELECT count(*) FROM ledger_entries WHERE booking_id=?)",Integer.class,b,b,b)).isZero();
        assertThat(mobile.profile(auth(h,"HELPER")).accountStatus()).isEqualTo("ACTIVE");
        assertThat(mobile.profile(auth(h,"HELPER")).approvalStatus()).isEqualTo("APPROVED");
        assertThat(presence.read(h,Instant.now()).online()).isTrue();
    }
    @Test void cancellationHttpPreservesOwnershipValidationAndResponseContract()throws Exception{
        long h=helper(20,85),other=helper(20,85.001),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        String path="/api/v1/bookings/"+b+"/cancel",body="{\"reason\":\"Unable to attend\"}";
        mvc.perform(post(path).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        for(var denied:List.of(auth(other,"HELPER"),auth(user("CUSTOMER"),"CUSTOMER")))
            assertThatThrownBy(()->jobs.cancel(denied,b,"Unable to attend")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(404));
        mvc.perform(post(path).header("Authorization","Bearer "+token(other,"HELPER")).contentType("application/json").content(body)).andExpect(status().isNotFound());
        mvc.perform(post(path).header("Authorization","Bearer "+token(customer,"CUSTOMER")).contentType("application/json").content(body)).andExpect(status().isConflict());
        mvc.perform(post(path).header("Authorization","Bearer "+token(user("ADMIN"),"ADMIN")).contentType("application/json").content(body)).andExpect(status().isForbidden());
        long unassigned=booking(null);
        assertThatThrownBy(()->jobs.cancel(auth(h,"HELPER"),unassigned,"Not mine")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(404));
        for(String reason:List.of(""," ","x".repeat(501))){
            mvc.perform(post(path).header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json")
                .content("{\"reason\":\""+reason+"\"}")).andExpect(status().isBadRequest());
        }
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("ASSIGNED");
        mvc.perform(post(path).header("Authorization","Bearer "+token(h,"HELPER")).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.helper_id").value(h));
    }
    @ParameterizedTest
    @ValueSource(strings={"SEARCHING","EN_ROUTE","STARTED","COMPLETED","PAID","DISPUTED","NO_HELPER"})
    void helperCancellationRejectsEveryUnapprovedState(String state){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jdbc.update("UPDATE bookings SET status=?::booking_status WHERE id=?",state,b);
        assertThatThrownBy(()->jobs.cancel(auth(h,"HELPER"),b,"Unable to attend")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(409));
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,b)).isEqualTo(state);
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @ParameterizedTest
    @ValueSource(strings={"BILL","PAYMENT","LEDGER"})
    void helperCancellationRejectsFinancialRecordsWithoutModifyingThem(String kind){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        if(kind.equals("BILL"))jdbc.update("""
            INSERT INTO billing_records(booking_id,actual_minutes,billable_minutes,hourly_rate_snapshot,minimum_hours_snapshot,
                subtotal_amount,commission_percent_snapshot,commission_amount,total_amount) VALUES (?,1,60,300,1,300,10,30,300)
            """,b);
        else{
            // A mismatched legacy ledger reference must also fail closed when its payment belongs to another booking.
            long paymentBooking=kind.equals("LEDGER")?booking(null):b;
            long payment=jdbc.queryForObject("INSERT INTO payments(booking_id,gateway,provider,amount) VALUES (?,'MOCK','mock',600) RETURNING id",Long.class,paymentBooking);
            if(kind.equals("LEDGER"))jdbc.update("INSERT INTO ledger_entries(payment_id,booking_id,entry_type,beneficiary,user_id,amount) VALUES (?,?,'ADJUSTMENT','HELPER',?,1)",payment,b,h);
        }
        long records=jdbc.queryForObject("SELECT (SELECT count(*) FROM billing_records WHERE booking_id=?)+(SELECT count(*) FROM payments WHERE booking_id=?)+(SELECT count(*) FROM ledger_entries WHERE booking_id=?)",Long.class,b,b,b);
        assertThatThrownBy(()->jobs.cancel(auth(h,"HELPER"),b,"Unable to attend")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("CANCELLATION_POLICY_REQUIRED"));
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT (SELECT count(*) FROM billing_records WHERE booking_id=?)+(SELECT count(*) FROM payments WHERE booking_id=?)+(SELECT count(*) FROM ledger_entries WHERE booking_id=?)",Long.class,b,b,b)).isEqualTo(records);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
    }
    @ParameterizedTest
    @ValueSource(strings={"started_at","otp_verified_at"})
    void helperCancellationRejectsAnInconsistentAlreadyStartedSession(String field){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jdbc.update("INSERT INTO job_sessions(booking_id,"+field+") VALUES (?,now())",b);
        assertThatThrownBy(()->jobs.cancel(auth(h,"HELPER"),b,"Unable to attend")).isInstanceOf(ApiException.class);
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void cancellationPreservesOfflinePresenceAndChangedKycEligibility(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        presence.offline(h);jdbc.update("UPDATE helper_profiles SET approval_status='REJECTED' WHERE user_id=?",h);
        long categories=jdbc.queryForObject("SELECT count(*) FROM helper_categories WHERE helper_id=?",Long.class,h);
        assertThat(jobs.cancel(auth(h,"HELPER"),b,"Unable to attend").status()).isEqualTo("CANCELLED");
        assertThat(mobile.profile(auth(h,"HELPER")).approvalStatus()).isEqualTo("REJECTED");
        assertThat(mobile.profile(auth(h,"HELPER")).accountStatus()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_categories WHERE helper_id=?",Long.class,h)).isEqualTo(categories);
        assertThat(presence.read(h,Instant.now()).online()).isFalse();
    }
    @Test void customerSearchingCancellationStillWithdrawsOffersAndRecordsOneCancellation(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        jobs.cancel(auth(customer,"CUSTOMER"),b,"Changed plans");jobs.cancel(auth(customer,"CUSTOMER"),b,"Retry");
        assertThat(jdbc.queryForObject("SELECT cancelled_by FROM cancellations WHERE booking_id=?",Long.class,b)).isEqualTo(customer);
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?",String.class,b,h)).isEqualTo("WITHDRAWN");
        assertThat(jdbc.queryForObject("SELECT status FROM helper_dispatch_attempts WHERE booking_id=?",String.class,b)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
        assertThat(jobs.details(auth(customer,"CUSTOMER"),b).status()).isEqualTo("CANCELLED");
    }
    @Test void concurrentHelperCancellationsPersistOneCancellationAndTwoEvents()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        var outcomes=race(()->jobs.cancel(auth(h,"HELPER"),b,"First request"),()->jobs.cancel(auth(h,"HELPER"),b,"Second request"));
        assertThat(outcomes).containsExactly(true,true);
        var cancelledAt=jdbc.queryForObject("SELECT cancelled_at FROM cancellations WHERE booking_id=?",OffsetDateTime.class,b);
        jobs.cancel(auth(h,"HELPER"),b,"Later retry");
        assertThat(jdbc.queryForObject("SELECT cancelled_at FROM cancellations WHERE booking_id=?",OffsetDateTime.class,b)).isEqualTo(cancelledAt);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=? AND cancelled_by=?",Integer.class,b,h)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.cancelled'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='BOOKING' AND entity_id=? AND action='HELPER_booking.cancelled'",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.cancelled'",Integer.class,b)).isEqualTo(2);
    }
    @Test void assignedBookingCannotIssueOtpOrStartBeforeArrival(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        assertThatThrownBy(()->jobs.issueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),b,"0000000")).isInstanceOf(ApiException.class);
        assertThat(jobs.cancel(auth(h,"HELPER"),b,"Unable to attend").status()).isEqualTo("CANCELLED");
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void cancellationAndJobStartRespectTheirExclusiveStates()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jobs.enRoute(auth(h,"HELPER"),b);jobs.arrived(auth(h,"HELPER"),b);
        var code=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);
        var outcomes=race(()->jobs.cancel(auth(h,"HELPER"),b,"Unable to attend"),()->jobs.start(auth(h,"HELPER"),b,code.code()));
        assertThat(outcomes).containsExactly(false,true);
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NOT NULL FROM job_sessions WHERE booking_id=?",Boolean.class,b)).isTrue();
    }
    @Test void cancellationAndTravelTransitionHaveOnlyOneWinner()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        var outcomes=race(()->jobs.cancel(auth(h,"HELPER"),b,"Unable to attend"),()->jobs.enRoute(auth(h,"HELPER"),b));
        assertThat(outcomes.stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
        boolean cancelled=outcomes.getFirst();
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo(cancelled?"CANCELLED":"EN_ROUTE");
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isEqualTo(cancelled);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type IN ('booking.cancelled','job.en_route')",Integer.class,b)).isEqualTo(1);
    }
    @Test void cancelledBookingsIgnoreLateDispatchCallbacksAndCannotBeAccepted(){
        long h=helper(20,85),other=helper(20,85.001),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jobs.cancel(auth(h,"HELPER"),b,"Unable to attend");
        int attempts=jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,b);
        int offers=jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,b);
        int events=jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?",Integer.class,b);
        for(int i=0;i<2;i++){dispatch.request(b);dispatch.dispatch(b);dispatch.timeout(b);}
        assertThatThrownBy(()->dispatch.accept(auth(h,"HELPER"),b)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->dispatch.accept(auth(other,"HELPER"),b)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,b)).isEqualTo(attempts);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,b)).isEqualTo(offers);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?",Integer.class,b)).isEqualTo(events);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,b)).isZero();
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("CANCELLED");
    }
    @Test void reservationReuseIsSafeAgainstConcurrentCancellation()throws Exception{
        long h=helper(20,85),first=booking(null),second=booking(null);dispatch.dispatch(first);dispatch.dispatch(second);
        dispatch.accept(auth(h,"HELPER"),first);
        var outcomes=race(()->jobs.cancel(auth(h,"HELPER"),first,"Unable to attend"),()->dispatch.accept(auth(h,"HELPER"),second));
        assertThat(outcomes.getFirst()).isTrue();
        if(!outcomes.get(1))dispatch.accept(auth(h,"HELPER"),second);
        assertThat(jobs.details(auth(h,"HELPER"),first).status()).isEqualTo("CANCELLED");
        assertThat(jobs.details(auth(h,"HELPER"),second).status()).isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,first)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE helper_id=? AND released_at IS NULL",Integer.class,h)).isEqualTo(1);
    }
    @Test void searchingCustomerCancellationAndAcceptanceHaveOnlyOneWinner()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);
        var outcomes=race(()->jobs.cancel(auth(customer,"CUSTOMER"),b,"Changed plans"),()->dispatch.accept(auth(h,"HELPER"),b));
        assertThat(outcomes.stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
        boolean cancelled=outcomes.getFirst();
        assertThat(jobs.details(auth(customer,"CUSTOMER"),b).status()).isEqualTo(cancelled?"CANCELLED":"ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(cancelled?1:0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,b)).isEqualTo(cancelled?0:1);
    }
    @ParameterizedTest
    @ValueSource(strings={"RESERVATION","OUTBOX"})
    void cancellationDatabaseFailuresRollbackEveryWorkflowChange(String failure){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        jdbc.update("INSERT INTO helper_overtime_requests(booking_id,helper_id,additional_minutes,status,expires_at) VALUES (?,?,30,'PENDING',?)",b,h,at(Instant.now().plusSeconds(300)));
        String constraint="cancellation_failure_"+b;
        assertThatThrownBy(()->new TransactionTemplate(transactions).execute(tx->{
            try{
                // These fault-injection constraints exist only inside this rolled-back, isolated test transaction.
                if(failure.equals("RESERVATION"))jdbc.execute("ALTER TABLE helper_booking_reservations ADD CONSTRAINT "+constraint+" CHECK (booking_id<>"+b+" OR released_at IS NULL)");
                else jdbc.execute("ALTER TABLE outbox ADD CONSTRAINT "+constraint+" CHECK (NOT (aggregate_type='HELPER_MOBILE' AND aggregate_id="+b+" AND event_type='booking.cancelled' AND payload->>'recipient_user_id'='"+h+"'))");
                jobs.cancel(auth(h,"HELPER"),b,"Unable to attend");
                return null;
            }finally{tx.setRollbackOnly();}
        })).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("ASSIGNED");
        assertThat(jobs.details(auth(h,"HELPER"),b).helperId()).isEqualTo(h);
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM helper_overtime_requests WHERE booking_id=?",String.class,b)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.cancelled'",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_type='BOOKING' AND entity_id=? AND action='HELPER_booking.cancelled'",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.cancelled'",Integer.class,b)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE connamespace=current_schema()::regnamespace AND conname=?",Integer.class,constraint)).isZero();
        assertThat(jobs.cancel(auth(h,"HELPER"),b,"Retry after recovery").status()).isEqualTo("CANCELLED");
    }
    @Test void cancellationIsInvisibleBeforeCommitAndOuterRollbackPreservesAssignment(){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            jobs.cancel(auth(h,"HELPER"),b,"Unable to attend");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
            var observed=CompletableFuture.supplyAsync(()->List.of(
                jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,b),
                jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b),
                jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.cancelled'",Integer.class,b)))
                .orTimeout(5,TimeUnit.SECONDS).join();
            assertThat(observed).containsExactly("ASSIGNED",0,0);
            tx.setRollbackOnly();
        });
        assertThat(jobs.details(auth(h,"HELPER"),b).status()).isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT released_at IS NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isZero();
        assertThat(jobs.cancel(auth(h,"HELPER"),b,"Retry after rollback").status()).isEqualTo("CANCELLED");
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"HELPER,false","HELPER,true","CUSTOMER,false","CUSTOMER,true"})
    void preArrivalCancellationKeepsStartCodeUnavailableAndRollsBackCleanly(String role,boolean rollback){
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        String pattern="dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+":job-otp:display:"+b+":*";
        var copies=redis.keys(pattern);assertThat(copies).isEmpty();
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            if(role.equals("HELPER"))jobs.cancel(auth(h,"HELPER"),b,"Cannot attend");
            else context.getBean(CustomerBookingService.class).cancelBooking(customer,b,new com.dosth.backend.dto.CustomerMobileDtos.BookingCancellationRequest("Cannot attend"));
            assertThat(jobs.details(auth(customer,"CUSTOMER"),b).status()).isEqualTo("CANCELLED");
            if(rollback)tx.setRollbackOnly();
        });
        assertThat(jobs.details(auth(customer,"CUSTOMER"),b).status()).isEqualTo(rollback?"ASSIGNED":"CANCELLED");
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),b)).isInstanceOf(ApiException.class);
        assertThat(redis.keys(pattern)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(rollback?0:1);
    }
    @Test void overtimeExpiryIsDurableAndRepeatedCustomerDecisionsDoNotExtendAgain(){
        long h=helper(20,85),b=assignedAndArrived(h);var code=jobs.issueStartOtp(auth(customer,"CUSTOMER"),b);jobs.start(auth(h,"HELPER"),b,code.code());
        var approved=overtime.request(auth(h,"HELPER"),b,30);overtime.decide(auth(customer,"CUSTOMER"),b,approved.id(),true);
        var end=jdbc.queryForObject("SELECT occupied_end FROM helper_booking_reservations WHERE booking_id=?",OffsetDateTime.class,b);
        overtime.decide(auth(customer,"CUSTOMER"),b,approved.id(),true);
        assertThat(jdbc.queryForObject("SELECT occupied_end FROM helper_booking_reservations WHERE booking_id=?",OffsetDateTime.class,b)).isEqualTo(end);
        var expired=overtime.request(auth(h,"HELPER"),b,30);
        jdbc.update("UPDATE helper_overtime_requests SET created_at=now()-interval '2 minutes',expires_at=now()-interval '1 second' WHERE id=?",expired.id());
        assertThatThrownBy(()->overtime.decide(auth(customer,"CUSTOMER"),b,expired.id(),true)).isInstanceOf(HelperOvertimeService.OvertimeExpired.class);
        assertThat(jdbc.queryForObject("SELECT status FROM helper_overtime_requests WHERE id=?",String.class,expired.id())).isEqualTo("EXPIRED");
        assertThatThrownBy(()->overtime.decide(auth(user("CUSTOMER"),"CUSTOMER"),b,approved.id(),true)).isInstanceOf(ApiException.class);
        jobs.complete(auth(h,"HELPER"),b);
        assertThat(overtime.decide(auth(customer,"CUSTOMER"),b,approved.id(),true).status()).isEqualTo("APPROVED");
    }
    @Test void automaticRecoveryRetainsFutureWakeupsAndDoesNotDuplicatePendingWork(){
        long b=booking(Instant.now().plusSeconds(172800));
        var recovery=new HelperWorkflowRecovery(jdbc,dispatch);recovery.recover();recovery.recover();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='dispatch.work' AND helper_consumed_at IS NULL",Integer.class,b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT available_at>now() FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='dispatch.work'",Boolean.class,b)).isTrue();
        dispatch.dispatch(b);assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,b)).isZero();
    }
    @Test void currentApprovalProtectsWorkflowEndpointsWhileAssignedCancellationStillReturnsItsView()throws Exception{
        long h=helper(20,85),b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);
        String token=token(h,"HELPER");
        for(String approval:List.of("PENDING_APPROVAL","REJECTED")){
            jdbc.update("UPDATE helper_profiles SET approval_status=?::helper_approval_status WHERE user_id=?",approval,h);
            for(String path:List.of("/api/v1/helpers/me/job-requests","/api/v1/helpers/me/availability-windows","/api/v1/bookings","/api/v1/bookings/"+b))
                mvc.perform(get(path).header("Authorization","Bearer "+token)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
            for(String operation:List.of("accept","reject","en-route","arrived","complete"))
                mvc.perform(post("/api/v1/bookings/"+b+"/"+operation).header("Authorization","Bearer "+token)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
            mvc.perform(put("/api/v1/helpers/me/availability-windows").header("Authorization","Bearer "+token).contentType("application/json").content("{\"windows\":[]}")).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/bookings/"+b+"/start").header("Authorization","Bearer "+token).contentType("application/json").content("{\"code\":\"123456\"}")).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/bookings/"+b+"/overtime-requests").header("Authorization","Bearer "+token).contentType("application/json").content("{\"minutes\":30}")).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/bookings/"+b+"/cancel").header("Authorization","Bearer "+token).contentType("application/json").content("{\"reason\":\"Unable to attend\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,b)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,b)).isEqualTo(1);
    }
    private long assignedAndArrived(long h){long b=booking(null);dispatch.dispatch(b);dispatch.accept(auth(h,"HELPER"),b);jobs.enRoute(auth(h,"HELPER"),b);jobs.arrived(auth(h,"HELPER"),b);return b;}
    private long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"wf-"+UUID.randomUUID().toString().substring(0,16),role);}
    private long helper(double latitude,double longitude){
        long id=user("HELPER");helpers.add(id);jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Helper','APPROVED')",id);
        jdbc.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",id,category);
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')",id);
        try{var bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB),"png",bytes);
            for(var type:KycDocumentType.values()){String key=storage.newKey(id,type,"png");files.add(key);storage.write(key,bytes.toByteArray());jdbc.update("""
                INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                """,id,type.name(),key,bytes.size(),KycUploadValidator.hash(bytes.toByteArray()));}
        }catch(Exception e){throw new IllegalStateException(e);}
        mobile.setAvailability(auth(id,"HELPER"),new AvailabilityRequest(true));mobile.updateLocation(auth(id,"HELPER"),new LocationRequest(latitude,longitude,5d,Instant.now()));return id;
    }
    private long booking(Instant scheduled){return jdbc.queryForObject("""
        INSERT INTO bookings(customer_id,category_id,booking_type,address_text,service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
        VALUES (?,?,?::booking_type,'Synthetic address',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,2,300,1,10,600) RETURNING id
        """,Long.class,customer,category,scheduled==null?"INSTANT":"SCHEDULED",scheduled==null?null:at(scheduled));}
    private List<Boolean> race(Callable<?> first,Callable<?> second)throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch ready=new CountDownLatch(2),go=new CountDownLatch(1);
        try{List<Future<Boolean>> results=new ArrayList<>();for(var action:List.of(first,second))results.add(pool.submit(()->{ready.countDown();go.await();try{action.call();return true;}catch(ApiException e){return false;}}));assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();go.countDown();return List.of(results.get(0).get(15,TimeUnit.SECONDS),results.get(1).get(15,TimeUnit.SECONDS));}finally{pool.shutdownNow();}
    }
    private JwtAuthenticationToken auth(long id,String role){return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256").subject(Long.toString(id)).expiresAt(Instant.now().plusSeconds(600)).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));}
    private String token(long id,String role){return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(id)).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600)).claim("token_type","access").claim("roles",List.of(role)).build())).getTokenValue();}
    private OffsetDateTime at(Instant t){return t.atOffset(ZoneOffset.UTC);}
}
