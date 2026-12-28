package com.dosth.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Prevents enabling SSFE when its existing durable Helper worker is unavailable. */
@Component
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
@DependsOnDatabaseInitialization
public class ScheduledFulfilmentStartupGuard {
    public ScheduledFulfilmentStartupGuard(HelperWorkflowProperties workflows, Environment environment,JdbcTemplate jdbc) {
        if (!workflows.enabled()) {
            throw new IllegalStateException("Scheduled fulfilment requires helper.workflows.enabled=true");
        }
        if (!workflows.automaticDispatch()) {
            throw new IllegalStateException("Scheduled fulfilment requires helper.workflows.automatic-dispatch=true for bounded retry and recovery");
        }
        if (!environment.getProperty("helper.messaging.enabled", Boolean.class, false)) {
            throw new IllegalStateException("Scheduled fulfilment requires helper.messaging.enabled=true for durable event processing");
        }
        Boolean schemaReady=jdbc.queryForObject("""
                SELECT to_regclass('helper_service_areas') IS NOT NULL
                   AND to_regclass('scheduled_capacity_holds') IS NOT NULL
                   AND to_regclass('scheduled_fulfilment_assignments') IS NOT NULL
                   AND EXISTS(SELECT 1 FROM information_schema.columns
                       WHERE table_schema=current_schema() AND table_name='scheduled_fulfilment_assignments'
                         AND column_name='readiness_assessment')
                """,Boolean.class);
        if(!Boolean.TRUE.equals(schemaReady)) throw new IllegalStateException("Scheduled fulfilment requires Flyway migrations V31 through V34");
    }
}
