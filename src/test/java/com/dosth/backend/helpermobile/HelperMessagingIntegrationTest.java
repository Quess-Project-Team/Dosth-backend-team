package com.dosth.backend.helpermobile;

import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.service.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Existing RabbitMQ, dedicated durable test queues, isolated DB schema, real native WebSocket handshake. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperMessagingIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        HelperWorkflowTestMigrations.configureCurrent(r,HelperWorkflowTestMigrations.SCHEMA+"_mq");
        r.add("helper.messaging.enabled",()->true);r.add("helper.realtime.enabled",()->true);
        r.add("helper.messaging.namespace",()->"dosth.helper-mobile.test_"+HelperWorkflowTestMigrations.SCHEMA);
        r.add("helper.messaging.consumer-enabled",()->false);
        r.add("helper.messaging.poll-initial-delay-ms",()->3600000);
    }
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired HelperBroker broker;
    @Autowired HelperOutboxWorker worker;
    @Autowired HelperWorkflowEvents events;
    @Autowired HelperRealtimeHandler realtime;
    @Autowired HelperPushWorker push;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    @Autowired JwtEncoder encoder;
    @MockitoBean HelperPushGateway gateway;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.app-audience}") String audience;
    long helper,other,customer,booking;
    @BeforeEach void seed(){
        broker.stopConsumer();reset(gateway);
        helper=user("HELPER");other=user("HELPER");customer=user("CUSTOMER");
        for(long h:List.of(helper,other))jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Helper','APPROVED')",h);
        long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"mq-"+UUID.randomUUID());
        booking=jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT','ASSIGNED','Synthetic address',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,2,300,1,10,600) RETURNING id
            """,Long.class,customer,helper,category);
    }
    @AfterEach void stop(){broker.stopConsumer();}
    @AfterAll static void cleanup(@Autowired HelperBroker broker){broker.deleteTestTopology();}
    @Test void durablePublishConsumerRestartDuplicateAndAuthenticatedScopedWebSocket()throws Exception{
        Listener mine=new Listener(),theirs=new Listener();WebSocket own=connect(helper,"HELPER",mine),otherSocket=connect(other,"HELPER",theirs);
        try{
            long id=emit("booking.assigned",helper);assertThat(worker.publishOne()).isTrue();
            assertThat(broker.readyMessages()).isPositive(); // Consumer is stopped; event remains in the existing broker.
            broker.listen(worker);String delivered=mine.messages.poll(10,TimeUnit.SECONDS);assertThat(delivered).contains("booking.assigned").contains("\"event_id\":"+id);
            assertThat(delivered).contains("\"reconcile_path\":\"/api/v1/bookings/"+booking+"\"").contains("AT_LEAST_ONCE_REST_AUTHORITATIVE").contains("\"server_time\":");
            assertThat(meters.get("helper.workflow.attempts").tags("channel","BROKER","outcome","CONFIRMED").counter().count()).isPositive();
            assertThat(meters.get("helper.dispatch.latency").tag("stage","NOTIFICATION_READY").timer().count()).isPositive();
            assertThat(theirs.messages.poll(300,TimeUnit.MILLISECONDS)).isNull();
            worker.consume(id);worker.consume(id);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,id)).isEqualTo(1);
            assertThat(mine.messages.poll(200,TimeUnit.MILLISECONDS)).isNull();
            own.sendText("{\"recipient_user_id\":"+other+"}",true).join();assertThat(mine.closed.get(5,TimeUnit.SECONDS)).isEqualTo(1008);
        }finally{own.abort();otherSocket.abort();}
    }
    @Test void lateAssignmentAfterCancellationIsDroppedWithoutDisconnectingTheAuthenticatedHelper()throws Exception{
        Listener mine=new Listener();var socket=connect(helper,"HELPER",mine);
        try{
            long stale=emit("booking.assigned",helper);
            jdbc.update("UPDATE bookings SET status='CANCELLED' WHERE id=?",booking);
            worker.consume(stale);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,stale)).isZero();
            // Exercise the second authorization check if cancellation wins between consume and socket delivery.
            realtime.deliver(new Event(stale,helper,booking,"booking.assigned",Instant.now()));
            assertThat(mine.messages.poll(200,TimeUnit.MILLISECONDS)).isNull();
            assertThat(mine.closed.isDone()).isFalse();
            long cancelled=emit("booking.cancelled",helper);worker.consume(cancelled);
            assertThat(mine.messages.poll(5,TimeUnit.SECONDS)).contains("booking.cancelled");
        }finally{socket.abort();}
    }
    @Test void rejectedRolesExpiredTokensAndAnonymousCannotHandshake(){
        for(String role:List.of("CUSTOMER","ADMIN"))assertThatThrownBy(()->connect(helper,role,new Listener())).isInstanceOf(CompletionException.class);
        assertThatThrownBy(()->HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:"+port+"/api/v1/helpers/events"),new Listener()).join()).isInstanceOf(CompletionException.class);
        String expired=token(helper,"HELPER",Instant.now().minusSeconds(120));
        assertThatThrownBy(()->HttpClient.newHttpClient().newWebSocketBuilder().header("Authorization","Bearer "+expired).buildAsync(URI.create("ws://127.0.0.1:"+port+"/api/v1/helpers/events"),new Listener()).join()).isInstanceOf(CompletionException.class);
    }
    @Test void staleAccountAndUnownedPayloadCannotReceiveEvents()throws Exception{
        Listener listener=new Listener();var socket=connect(helper,"HELPER",listener);
        try{
            long unauthorized=emit("booking.assigned",other);worker.consume(unauthorized);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,unauthorized)).isZero();
            jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",helper);
            long id=emit("booking.assigned",helper);worker.consume(id);
            assertThat(listener.messages.poll(300,TimeUnit.MILLISECONDS)).isNull();
        }finally{socket.abort();}
    }
    @Test void customerAssignmentNotificationsRemainOwnedAndDeduplicated()throws Exception{
        Listener helperListener=new Listener();var helperSocket=connect(helper,"HELPER",helperListener);
        try{
            long owned=emit("booking.assigned",customer);worker.consume(owned);worker.consume(owned);
            assertThat(jdbc.queryForList("SELECT user_id FROM notifications WHERE helper_outbox_id=?",Long.class,owned))
                .containsExactly(customer);
            assertThat(helperListener.messages.poll(300,TimeUnit.MILLISECONDS)).isNull();

            long unrelated=user("CUSTOMER"),forged=emit("booking.assigned",unrelated);worker.consume(forged);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,forged)).isZero();

            jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",customer);
            long restricted=emit("booking.assigned",customer);worker.consume(restricted);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,restricted)).isZero();
        }finally{helperSocket.abort();}
    }
    @Test void helperCancellationPersistsAndConsumesBothParticipantEventsWithoutDuplicates()throws Exception{
        Listener mine=new Listener(),outsider=new Listener();var own=connect(helper,"HELPER",mine);var otherSocket=connect(other,"HELPER",outsider);
        try(var client=HttpClient.newHttpClient()){
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/bookings/"+booking+"/cancel"))
                .header("Authorization","Bearer "+token(helper,"HELPER",Instant.now().plusSeconds(600)))
                .header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"Private cancellation reason\"}")).build();
            assertThat(client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            assertThat(client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            var ids=jdbc.queryForList("SELECT id FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='booking.cancelled' ORDER BY id",Long.class,booking);
            assertThat(ids).hasSize(2);
            for(long id:ids){worker.consume(id);worker.consume(id);}
            assertThat(jdbc.queryForList("SELECT user_id FROM notifications WHERE booking_id=? AND event_type='booking.cancelled'",Long.class,booking))
                .containsExactlyInAnyOrder(customer,helper);
            String delivered=mine.messages.poll(5,TimeUnit.SECONDS);
            assertThat(delivered).contains("booking.cancelled").contains("\"booking_id\":"+booking).doesNotContain("Private cancellation reason");
            assertThat(mine.messages.poll(300,TimeUnit.MILLISECONDS)).isNull();
            assertThat(outsider.messages.poll(300,TimeUnit.MILLISECONDS)).isNull();

            long forged=emit("booking.cancelled",user("CUSTOMER"));worker.consume(forged);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,forged)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
            verifyNoInteractions(gateway);
        }finally{own.abort();otherSocket.abort();}
    }
    @Test void consumerFailureUsesBoundedDurableRetryAndOperatorRecovery(){
        long id=emit("booking.assigned",helper);
        for(int n=0;n<4;n++)assertThat(worker.deliveryFailed(id)).isTrue();
        assertThat(worker.deliveryFailed(id)).isFalse();assertThat(jdbc.queryForObject("SELECT status::text FROM outbox WHERE id=?",String.class,id)).isEqualTo("FAILED");
        worker.consume(id);worker.consume(id);
        assertThat(jdbc.queryForObject("SELECT helper_consumed_at FROM outbox WHERE id=?",java.sql.Timestamp.class,id)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,id)).isZero();
        worker.retry(id);assertThat(jdbc.queryForObject("SELECT status::text FROM outbox WHERE id=?",String.class,id)).isEqualTo("PENDING");
        worker.consume(id);assertThat(jdbc.queryForObject("SELECT helper_consumed_at IS NOT NULL FROM outbox WHERE id=?",Boolean.class,id)).isTrue();
    }
    @Test void pushFailureRetriesWithoutLeakingTokensThenRecordsProviderAcknowledgment()throws Exception{
        long id=emit("booking.assigned",helper);worker.consume(id);
        jdbc.update("INSERT INTO helper_notification_devices(installation_id,user_id,platform,provider_token) VALUES (?,?,'ANDROID',?)",UUID.randomUUID().toString(),helper,"synthetic-private-device-token");
        when(gateway.send(anyString(),any())).thenThrow(new IllegalStateException("synthetic-private-device-token"));
        // Isolate the selected notification from earlier methods' pending deliveries.
        jdbc.update("UPDATE notifications SET helper_next_attempt_at=now()+interval '1 day' WHERE helper_outbox_id IS NOT NULL AND helper_outbox_id<>?",id);
        assertThat(push.deliverOne()).isTrue();assertThat(jdbc.queryForObject("SELECT last_error FROM notifications WHERE helper_outbox_id=?",String.class,id)).isEqualTo("PUSH_PROVIDER_REJECTED");
        jdbc.update("UPDATE notifications SET helper_next_attempt_at=now() WHERE helper_outbox_id=?",id);
        doReturn("synthetic-provider-ack").when(gateway).send(anyString(),any());push.deliverOne();
        assertThat(jdbc.queryForObject("SELECT status::text FROM notifications WHERE helper_outbox_id=?",String.class,id)).isEqualTo("SENT");
        verify(gateway,times(2)).send(eq("synthetic-private-device-token"),any());
    }
    private long emit(String type,long recipient){events.emit(booking,recipient,type,Instant.now());return jdbc.queryForObject("SELECT max(id) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?",Long.class,booking);}
    private long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"mq-"+UUID.randomUUID().toString().substring(0,16),role);}
    private WebSocket connect(long id,String role,Listener listener){return HttpClient.newHttpClient().newWebSocketBuilder().header("Authorization","Bearer "+token(id,role,Instant.now().plusSeconds(600))).buildAsync(URI.create("ws://127.0.0.1:"+port+"/api/v1/helpers/events"),listener).join();}
    private String token(long id,String role,Instant expires){return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(id)).issuedAt(Instant.now().minusSeconds(300)).expiresAt(expires).claim("token_type","access").claim("roles",List.of(role)).build())).getTokenValue();}
    static class Listener implements WebSocket.Listener{
        final BlockingQueue<String> messages=new LinkedBlockingQueue<>();final CompletableFuture<Integer> closed=new CompletableFuture<>();final StringBuilder buffer=new StringBuilder();
        public void onOpen(WebSocket ws){ws.request(1);}
        public CompletionStage<?> onText(WebSocket ws,CharSequence data,boolean last){buffer.append(data);if(last){messages.add(buffer.toString());buffer.setLength(0);}ws.request(1);return null;}
        public CompletionStage<?> onClose(WebSocket ws,int code,String reason){closed.complete(code);return null;}
    }
}
