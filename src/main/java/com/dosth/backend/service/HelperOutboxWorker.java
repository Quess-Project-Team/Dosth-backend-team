package com.dosth.backend.service;

import com.dosth.backend.dto.HelperWorkflowDtos.Event;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.messaging.enabled"},havingValue="true")
public class HelperOutboxWorker {
    @org.springframework.beans.factory.annotation.Autowired private HelperDispatchDiagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperFanoutService fanout;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReconfirmationService scheduledReconfirmation;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReadinessService scheduledReadiness;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReplacementService scheduledReplacement;
    private final HelperWorkflowMetrics metrics;
    private final JdbcTemplate jdbc;private final HelperBroker broker;private final HelperDispatchService dispatch;
    private final HelperNotificationAudience audience;private final ObjectProvider<HelperRealtimeHandler> realtime;private final ObjectMapper json;
    public HelperOutboxWorker(JdbcTemplate jdbc,HelperBroker broker,HelperDispatchService dispatch,HelperNotificationAudience audience,
            ObjectProvider<HelperRealtimeHandler> realtime,ObjectMapper json,HelperWorkflowMetrics metrics){this.jdbc=jdbc;this.broker=broker;this.dispatch=dispatch;this.audience=audience;this.realtime=realtime;this.json=json;this.metrics=metrics;}
    @Transactional public boolean publishOne(){
        var ids=jdbc.query("SELECT id FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND status='PENDING' AND helper_consumed_at IS NULL AND available_at<=now() ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 1",(r,n)->r.getLong(1));
        if(ids.isEmpty())return false;long id=ids.getFirst();
        try{
            broker.publish(id);
            jdbc.update("UPDATE outbox SET status='PUBLISHED',published_at=now(),attempts=attempts+1,last_error=NULL WHERE id=?",id);
            metrics.record(HelperWorkflowMetrics.Channel.BROKER,HelperWorkflowMetrics.Outcome.CONFIRMED);
        }catch(Exception e){
            jdbc.update("UPDATE outbox SET attempts=attempts+1,status=CASE WHEN attempts+1>=12 THEN 'FAILED'::outbox_status ELSE 'PENDING'::outbox_status END,available_at=now()+interval '5 seconds',last_error='BROKER_CONFIRM_FAILED' WHERE id=?",id);
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            metrics.record(HelperWorkflowMetrics.Channel.BROKER,HelperWorkflowMetrics.Outcome.FAILED);
        }
        return true;
    }
    @Transactional public void consume(long id){
        var candidates=jdbc.queryForList("SELECT aggregate_id,coalesce((payload->>'recipient_user_id')::bigint,0) AS recipient FROM outbox WHERE id=? AND aggregate_type='HELPER_MOBILE' AND helper_consumed_at IS NULL AND status IN ('PENDING','PUBLISHED') AND available_at<=now()",id);
        if(candidates.isEmpty())return;
        var candidate=candidates.getFirst();
        long candidateRecipient=((Number)candidate.get("recipient")).longValue();
        // Acquire actor-before-booking locks only for user-targeted deliveries; workflow commands manage canonical helper->booking lock order.
        if(candidateRecipient>0)audience.lockDelivery(candidateRecipient,((Number)candidate.get("aggregate_id")).longValue());
        var rows=jdbc.queryForList("SELECT aggregate_id,event_type,payload::text,created_at FROM outbox WHERE id=? AND aggregate_type='HELPER_MOBILE' AND helper_consumed_at IS NULL AND status IN ('PENDING','PUBLISHED') AND available_at<=now() FOR UPDATE",id);
        if(rows.isEmpty())return;var row=rows.getFirst();long booking=((Number)row.get("aggregate_id")).longValue();String type=(String)row.get("event_type");
        int generation;
        try{
            var payload=json.readTree((String)row.get("payload"));generation=payload.path("assignment_generation").asInt(0);
            if(!audience.validGeneration(payload.path("recipient_user_id").asLong(),booking,type,generation)){metrics.record(HelperWorkflowMetrics.Channel.CONSUMER,HelperWorkflowMetrics.Outcome.SKIPPED);consumed(id);return;}
        }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored Helper event");}
        if(type.equals("dispatch.work")){dispatch.dispatch(booking);consumed(id);return;}
        if(type.equals("dispatch.timeout")){dispatch.timeout(booking);consumed(id);return;}
        if(type.equals("scheduled.reconfirmation.deadline")){
            if(scheduledReconfirmation==null)throw new IllegalStateException("Scheduled reconfirmation processing is not enabled");
            scheduledReconfirmation.expire(booking,generation);consumed(id);return;
        }
        if(type.equals("scheduled.readiness.verify")){
            if(scheduledReadiness==null)throw new IllegalStateException("Scheduled readiness processing is not enabled");
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void afterCommit(){
                        try{scheduledReadiness.verify(booking,generation);}
                        catch(RuntimeException failure){
                            org.slf4j.LoggerFactory.getLogger(HelperOutboxWorker.class).warn(
                                    "scheduled_readiness_verification_deferred booking={} generation={} reason={}",
                                    booking,generation,failure.getClass().getSimpleName());
                        }
                    }
                });
            consumed(id);return;
        }
        if(type.equals("scheduled.replacement.requested")){
            if(scheduledReplacement==null)throw new IllegalStateException("Scheduled replacement processing is not enabled");
            scheduledReplacement.replaceCurrent(booking,generation,"SCHEDULED_HELPER_UNAVAILABLE",null);
            consumed(id);return;
        }
        if(type.equals("dispatch.fanout")||type.equals("dispatch.notify")){
            if(fanout==null||!fanout.enabled())throw new IllegalStateException("Fan-out processing is not enabled");
            if(type.equals("dispatch.fanout"))fanout.page(booking);else fanout.notifyPage(booking);
            consumed(id);return;
        }
        try{
            var payload=json.readTree((String)row.get("payload"));long recipient=payload.path("recipient_user_id").asLong();
            if(recipient<=0||!audience.allowed(recipient,booking,type)||audience.obsolete(booking,type)){metrics.record(HelperWorkflowMetrics.Channel.CONSUMER,HelperWorkflowMetrics.Outcome.SKIPPED);consumed(id);return;}
            jdbc.update("""
                INSERT INTO notifications(user_id,booking_id,event_type,channel,helper_outbox_id) VALUES (?,?,?,'PUSH',?)
                ON CONFLICT(helper_outbox_id,user_id,channel) WHERE helper_outbox_id IS NOT NULL DO NOTHING
                """,recipient,booking,type,id);
            var handler=realtime.getIfAvailable();
            if(handler!=null){
                var event=new Event(id,recipient,booking,type,((java.sql.Timestamp)row.get("created_at")).toInstant(),generation);
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization(){
                        @Override public void afterCommit(){handler.deliver(event);}
                    });
            }
            diagnostics.latency(HelperDispatchDiagnostics.Stage.NOTIFICATION_READY,((java.sql.Timestamp)row.get("created_at")).toInstant(),Instant.now());
            consumed(id);
        }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored Helper event");}
    }
    private void consumed(long id){jdbc.update("UPDATE outbox SET helper_consumed_at=now() WHERE id=?",id);metrics.record(HelperWorkflowMetrics.Channel.CONSUMER,HelperWorkflowMetrics.Outcome.CONSUMED);}
    @Transactional public boolean deliveryFailed(long id){
        jdbc.update("UPDATE outbox SET helper_delivery_attempts=helper_delivery_attempts+1,status=CASE WHEN helper_delivery_attempts+1>=5 THEN 'FAILED'::outbox_status ELSE 'PENDING'::outbox_status END,available_at=now()+interval '5 seconds',last_error='CONSUMER_RETRY' WHERE id=? AND aggregate_type='HELPER_MOBILE' AND helper_consumed_at IS NULL",id);
        boolean retry=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM outbox WHERE id=? AND aggregate_type='HELPER_MOBILE' AND status='PENDING')",Boolean.class,id));
        metrics.record(HelperWorkflowMetrics.Channel.CONSUMER,retry?HelperWorkflowMetrics.Outcome.RETRY:HelperWorkflowMetrics.Outcome.FAILED);return retry;
    }
    /** Operator recovery only: replaying an event is idempotent; broker DLQ retains failed deliveries. */
    @Transactional public void retry(long id){jdbc.update("UPDATE outbox SET status='PENDING',available_at=now(),last_error=NULL,attempts=0,helper_delivery_attempts=0 WHERE id=? AND aggregate_type='HELPER_MOBILE' AND helper_consumed_at IS NULL",id);}
}
