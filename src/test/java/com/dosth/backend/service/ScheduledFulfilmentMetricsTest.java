package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class ScheduledFulfilmentMetricsTest {
    @Test void recordsOnlyBoundedStageAndOutcomeTags() {
        var registry=new SimpleMeterRegistry();
        var metrics=new ScheduledFulfilmentMetrics(registry);
        metrics.record(ScheduledFulfilmentMetrics.Stage.REPLACEMENT,ScheduledFulfilmentMetrics.Outcome.REPLACED);
        assertThat(registry.get("scheduled.fulfilment.events").tag("stage","REPLACEMENT").tag("outcome","REPLACED").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.getMeters()).hasSize(1);
    }
}
