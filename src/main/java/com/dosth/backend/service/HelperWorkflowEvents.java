package com.dosth.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Persisted in the caller's business transaction. No broker success is published before commit. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperWorkflowEvents {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperWorkflowProperties policy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    public HelperWorkflowEvents(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    /** One set-based statement keeps terminal round cleanup out of per-recipient Java loops. */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void withdrawOffers(long booking,Long winner,Instant now){
        boolean generations=generationsEnabled();
        String generation=generations?"assignment_generation":"0 AS assignment_generation";
        String envelope=generations?" || jsonb_build_object('assignment_generation',assignment_generation)":"";
        jdbc.update("""
            WITH withdrawn AS (
                UPDATE helper_job_offers SET status='WITHDRAWN',responded_at=?
                WHERE booking_id=? AND status='PENDING' AND (?::bigint IS NULL OR helper_id<>?)
                RETURNING helper_id,%s
            )
            INSERT INTO outbox(aggregate_type,aggregate_id,event_type,payload,available_at)
            SELECT DISTINCT 'HELPER_MOBILE',?,'dispatch.withdrawn',
                jsonb_build_object('booking_id',?::bigint,'recipient_user_id',helper_id)%s,?::timestamptz
            FROM withdrawn
            """.formatted(generation,envelope),at(now),booking,winner,winner,booking,booking,at(now));
    }
    public void emit(long booking,Long recipient,String type,Instant available){
        int generation=generationsEnabled()?jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,booking):0;
        emit(booking,recipient,type,available,generation);
    }
    public void emit(long booking,Long recipient,String type,Instant available,int generation){
        try{
            Map<String,Object> values=new java.util.LinkedHashMap<>();values.put("booking_id",booking);values.put("recipient_user_id",recipient==null?0:recipient);
            if(generationsEnabled())values.put("assignment_generation",generation);
            String payload=json.writeValueAsString(values);
            jdbc.update("""
                INSERT INTO outbox(aggregate_type,aggregate_id,event_type,payload,available_at)
                VALUES ('HELPER_MOBILE',?,?,?::jsonb,?)
                """,booking,type,payload,at(available));
        }catch(JsonProcessingException e){throw new IllegalStateException("Helper event serialization failed");}
    }
    private boolean generationsEnabled(){return policy!=null&&policy.lifecycle().enabled()||scheduledPolicy!=null&&scheduledPolicy.enabled();}
}
