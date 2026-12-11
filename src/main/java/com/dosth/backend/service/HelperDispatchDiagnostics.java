package com.dosth.backend.service;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fixed stage tags and aggregate counts; never logs coordinates, documents or candidate identities. */
@Component
public class HelperDispatchDiagnostics {
    private final MeterRegistry meters;
    public HelperDispatchDiagnostics(MeterRegistry meters){this.meters=meters;}
    public void discovery(Map<String,Long> counts,Duration elapsed){
        counts.forEach((reason,count)->{if(count>0)meters.counter("helper.dispatch.candidates","reason",reason).increment(count);});
        meters.timer("helper.dispatch.discovery").record(elapsed);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("dispatch_discovery counts={} elapsed_ms={}",counts,elapsed.toMillis());
    }
}
