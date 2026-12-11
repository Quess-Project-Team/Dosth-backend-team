package com.dosth.backend.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Database reconciliation recovers missed wakeups after application/broker restarts. */
@Component
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.workflows.automatic-dispatch"},havingValue="true")
public class HelperWorkflowRecovery {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperFanoutService fanout;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    private final JdbcTemplate jdbc;private final HelperDispatchService dispatch;
    public HelperWorkflowRecovery(JdbcTemplate jdbc,HelperDispatchService dispatch){this.jdbc=jdbc;this.dispatch=dispatch;}
    @Scheduled(initialDelayString="${helper.workflows.recovery-delay-ms:10000}",fixedDelayString="${helper.workflows.recovery-delay-ms:10000}")
    public void recover(){
        if(lifecycle!=null)lifecycle.recoverExpiredSearches();
        if(fanout!=null)fanout.recover();
        var expired=jdbc.query("SELECT booking_id FROM helper_dispatch_attempts WHERE status='OPEN' AND expires_at<=now() ORDER BY expires_at LIMIT 50",(r,n)->r.getLong(1));
        for(long id:expired)dispatch.timeout(id);
        var searching=jdbc.query("""
            SELECT b.id FROM bookings b WHERE b.status='SEARCHING'
            AND NOT EXISTS(SELECT 1 FROM helper_dispatch_attempts d WHERE d.booking_id=b.id AND d.status='OPEN')
            AND NOT EXISTS(SELECT 1 FROM outbox o WHERE o.aggregate_type='HELPER_MOBILE' AND o.aggregate_id=b.id
                AND o.event_type='dispatch.work' AND o.helper_consumed_at IS NULL AND o.status IN ('PENDING','PUBLISHED'))
            ORDER BY b.id LIMIT 50
            """,(r,n)->r.getLong(1));
        for(long id:searching)dispatch.request(id);
    }
}
