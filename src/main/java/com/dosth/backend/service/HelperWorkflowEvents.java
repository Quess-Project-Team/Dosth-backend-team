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
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    public HelperWorkflowEvents(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public void emit(long booking,Long recipient,String type,Instant available){
        try{
            String payload=json.writeValueAsString(Map.of("booking_id",booking,"recipient_user_id",recipient==null?0:recipient));
            jdbc.update("""
                INSERT INTO outbox(aggregate_type,aggregate_id,event_type,payload,available_at)
                VALUES ('HELPER_MOBILE',?,?,?::jsonb,?)
                """,booking,type,payload,at(available));
        }catch(JsonProcessingException e){throw new IllegalStateException("Helper event serialization failed");}
    }
}
