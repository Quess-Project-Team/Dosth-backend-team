package com.dosth.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Prevents enabling SSFE when its existing durable Helper worker is unavailable. */
@Component
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledFulfilmentStartupGuard {
    public ScheduledFulfilmentStartupGuard(HelperWorkflowProperties workflows, Environment environment) {
        if (!workflows.enabled()) {
            throw new IllegalStateException("Scheduled fulfilment requires helper.workflows.enabled=true");
        }
        if (!environment.getProperty("helper.messaging.enabled", Boolean.class, false)) {
            throw new IllegalStateException("Scheduled fulfilment requires helper.messaging.enabled=true for durable event processing");
        }
    }
}
