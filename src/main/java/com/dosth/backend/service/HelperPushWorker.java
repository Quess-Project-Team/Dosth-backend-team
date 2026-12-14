package com.dosth.backend.service;

import com.dosth.backend.dto.HelperWorkflowDtos.Event;
import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable provider-acknowledged delivery. WebSocket delivery never marks a push as SENT. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperPushWorker {
    private final JdbcTemplate jdbc;private final HelperNotificationAudience audience;private final ObjectProvider<HelperPushGateway> gateway;
    private final HelperWorkflowMetrics metrics;
    public HelperPushWorker(JdbcTemplate jdbc,HelperNotificationAudience audience,ObjectProvider<HelperPushGateway> gateway,HelperWorkflowMetrics metrics){this.jdbc=jdbc;this.audience=audience;this.gateway=gateway;this.metrics=metrics;}
    @Transactional public boolean deliverOne(){
        var rows=jdbc.queryForList("SELECT n.*,coalesce((o.payload->>'assignment_generation')::integer,0) AS event_generation FROM notifications n JOIN outbox o ON o.id=n.helper_outbox_id WHERE n.status='PENDING' AND n.helper_next_attempt_at<=now() ORDER BY n.id FOR UPDATE OF n SKIP LOCKED LIMIT 1");
        if(rows.isEmpty())return false;var n=rows.getFirst();long id=((Number)n.get("id")).longValue(),user=((Number)n.get("user_id")).longValue(),booking=((Number)n.get("booking_id")).longValue();String type=(String)n.get("event_type");
        String failure="PUSH_PROVIDER_UNCONFIGURED";
        if(!audience.allowed(user,booking,type)||!audience.validGeneration(user,booking,type,((Number)n.get("event_generation")).intValue())){
            jdbc.update("UPDATE notifications SET status='FAILED',last_error='RECIPIENT_NO_LONGER_ELIGIBLE' WHERE id=?",id);metrics.record(HelperWorkflowMetrics.Channel.PUSH,HelperWorkflowMetrics.Outcome.SKIPPED);return true;
        }
        var provider=gateway.getIfAvailable();
        if(provider!=null){
            var tokens=jdbc.query("SELECT provider_token FROM helper_notification_devices WHERE user_id=? AND active ORDER BY installation_id",(r,k)->r.getString(1),user);
            failure=tokens.isEmpty()?"NO_ACTIVE_DEVICE":"PUSH_PROVIDER_REJECTED";
            if(!tokens.isEmpty())try{
                String receipt=null;var event=new Event(((Number)n.get("helper_outbox_id")).longValue(),user,booking,type,((java.sql.Timestamp)n.get("created_at")).toInstant(),((Number)n.get("event_generation")).intValue());
                for(String token:tokens){receipt=provider.send(token,event);if(receipt==null||receipt.isBlank()||receipt.length()>180)throw new IllegalStateException();}
                jdbc.update("UPDATE notifications SET status='SENT',attempts=attempts+1,provider_message_id=?,sent_at=now(),last_error=NULL WHERE id=?",receipt,id);metrics.record(HelperWorkflowMetrics.Channel.PUSH,HelperWorkflowMetrics.Outcome.PROVIDER_ACCEPTED);return true;
            }catch(Exception error){/* Provider exceptions may contain credentials/tokens: never persist or log them. */}
        }
        jdbc.update("UPDATE notifications SET attempts=attempts+1,status=CASE WHEN attempts+1>=5 THEN 'FAILED'::notification_status ELSE 'PENDING'::notification_status END,helper_next_attempt_at=now()+interval '30 seconds',last_error=? WHERE id=?",failure,id);
        metrics.record(HelperWorkflowMetrics.Channel.PUSH,HelperWorkflowMetrics.Outcome.FAILED);
        return true;
    }
}
