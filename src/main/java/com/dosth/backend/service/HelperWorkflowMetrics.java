package com.dosth.backend.service;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Attempt telemetry, not a durable delivery ledger. Fixed enums prevent identifier/PII tag cardinality. */
@Component
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperWorkflowMetrics {
    public enum Channel { BROKER,CONSUMER,PUSH }
    public enum Outcome { CONFIRMED,RETRY,FAILED,CONSUMED,SKIPPED,PROVIDER_ACCEPTED }
    private final MeterRegistry meters;
    public HelperWorkflowMetrics(MeterRegistry meters){this.meters=meters;}
    public void record(Channel channel,Outcome outcome){meters.counter("helper.workflow.attempts","channel",channel.name(),"outcome",outcome.name()).increment();}
}
