package com.dosth.backend.service;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Bounded-cardinality SSFE event counters; booking and helper identifiers are never metric tags. */
@Component
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledFulfilmentMetrics {
    public enum Stage { CAPACITY,DISCOVERY,ASSIGNMENT,RECONFIRMATION,READINESS,REPLACEMENT }
    public enum Outcome { ADMITTED,REJECTED,NO_CANDIDATES,OFFERS_CREATED,COMMITTED,CONFIRMED,UNAVAILABLE,READY,REPLACED,NO_HELPER }
    private final MeterRegistry meters;
    public ScheduledFulfilmentMetrics(MeterRegistry meters){this.meters=meters;}
    public void record(Stage stage,Outcome outcome){
        meters.counter("scheduled.fulfilment.events","stage",stage.name(),"outcome",outcome.name()).increment();
    }
}
