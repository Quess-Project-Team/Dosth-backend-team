package com.dosth.backend.service;

import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Same artifact invariants in both workflow modes; caller locks and authorizes the booking. */
@Service
public class BookingCancellationCleanup {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<HelperWorkflowEvents> events;
    private final ObjectProvider<HelperJobOtpVault> otpVault;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    public BookingCancellationCleanup(JdbcTemplate jdbc,ObjectProvider<HelperWorkflowEvents> events,ObjectProvider<HelperJobOtpVault> otpVault){this.jdbc=jdbc;this.events=events;this.otpVault=otpVault;}
    @Transactional(propagation=Propagation.MANDATORY)
    public void apply(long id,Instant now){
        var publisher=events.getIfAvailable();
        if(publisher!=null)publisher.withdrawOffers(id,null,now);
        else jdbc.update("UPDATE helper_job_offers SET status='WITHDRAWN',responded_at=? WHERE booking_id=? AND status='PENDING'",at(now),id);
        jdbc.update("UPDATE helper_dispatch_attempts SET status='CANCELLED' WHERE booking_id=? AND status='OPEN'",id);
        jdbc.update("UPDATE helper_booking_reservations SET released_at=? WHERE booking_id=? AND released_at IS NULL",at(now),id);
        if(scheduledPolicy!=null&&scheduledPolicy.enabled())
            jdbc.update("UPDATE scheduled_capacity_holds SET status='RELEASED',updated_at=? WHERE booking_id=? AND status<>'RELEASED'",at(now),id);
        if(scheduledPolicy!=null&&scheduledPolicy.enabled())
            jdbc.update("""
                UPDATE scheduled_fulfilment_assignments SET
                    reconfirmation_status=CASE WHEN reconfirmation_status='PENDING' THEN 'UNAVAILABLE' ELSE reconfirmation_status END,
                    readiness_status=CASE WHEN readiness_status='PENDING' THEN 'UNAVAILABLE' ELSE readiness_status END,
                    readiness_assessment=CASE WHEN readiness_status='PENDING' THEN 'BOOKING_CANCELLED' ELSE readiness_assessment END,
                    readiness_checked_at=CASE WHEN readiness_status='PENDING' THEN COALESCE(readiness_checked_at,?) ELSE readiness_checked_at END,
                    updated_at=?
                WHERE booking_id=? AND EXISTS(SELECT 1 FROM bookings b WHERE b.id=? AND b.status='CANCELLED')
                """,at(now),at(now),id,id);
        jdbc.update("UPDATE helper_overtime_requests SET status='CANCELLED',decided_at=? WHERE booking_id=? AND status='PENDING'",at(now),id);
        var verifiers=jdbc.query("SELECT start_otp_hash FROM job_sessions WHERE booking_id=? AND start_otp_hash IS NOT NULL FOR UPDATE",(r,n)->r.getString(1),id);
        jdbc.update("UPDATE job_sessions SET start_otp_hash=NULL,otp_expires_at=NULL WHERE booking_id=?",id);
        var vault=otpVault.getIfAvailable();
        if(vault!=null)for(String verifier:verifiers)vault.invalidateAfterCommit(id,verifier);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void notifyParticipants(long id,long customer,Long helper,Instant now){
        var publisher=events.getIfAvailable();if(publisher==null)return;
        publisher.emit(id,customer,"booking.cancelled",now);
        if(helper!=null)publisher.emit(id,helper,"booking.cancelled",now);
    }
}
