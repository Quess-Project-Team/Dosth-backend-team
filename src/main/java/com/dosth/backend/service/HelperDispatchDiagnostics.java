package com.dosth.backend.service;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fixed stage tags and aggregate counts; never logs coordinates, documents or candidate identities. */
@Component
public class HelperDispatchDiagnostics {
    public enum Stage { OFFERS_READY,NOTIFICATION_READY }
    private final MeterRegistry meters;
    public HelperDispatchDiagnostics(MeterRegistry meters){this.meters=meters;}
    public void latency(Stage stage,java.time.Instant began,java.time.Instant ended){
        meters.timer("helper.dispatch.latency","stage",stage.name()).record(ended.isBefore(began)?Duration.ZERO:Duration.between(began,ended));
    }
    /** Once per dispatch round, outside the reusable matching primitive's query budget. */
    public void prefilter(org.springframework.jdbc.core.JdbcTemplate jdbc,long category,java.time.Instant cutoff){
        var counts=jdbc.queryForMap("""
            SELECT count(*) FILTER(WHERE u.role<>'HELPER' OR u.status<>'ACTIVE') account_restricted,
                count(*) FILTER(WHERE h.approval_status<>'APPROVED') profile_not_approved,
                count(*) FILTER(WHERE NOT EXISTS(SELECT 1 FROM helper_categories hc JOIN categories c ON c.id=hc.category_id
                    WHERE hc.helper_id=h.user_id AND hc.category_id=? AND c.active)) category_mismatch,
                count(*) FILTER(WHERE l.updated_at IS NULL) snapshot_missing,
                count(*) FILTER(WHERE l.updated_at<?) snapshot_stale
            FROM helper_profiles h JOIN users u ON u.id=h.user_id LEFT JOIN helper_locations l ON l.helper_id=h.user_id
            """,category,cutoff.atOffset(java.time.ZoneOffset.UTC));
        counts.forEach((reason,value)->{long count=((Number)value).longValue();if(count>0)meters.counter("helper.dispatch.prefilter","reason",reason).increment(count);});
        org.slf4j.LoggerFactory.getLogger(getClass()).info("dispatch_prefilter counts={}",counts);
    }
    public void discovery(Map<String,Long> counts,Duration elapsed){
        counts.forEach((reason,count)->{if(count>0)meters.counter("helper.dispatch.candidates","reason",reason).increment(count);});
        meters.timer("helper.dispatch.discovery").record(elapsed);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("dispatch_discovery counts={} elapsed_ms={}",counts,elapsed.toMillis());
    }
}
