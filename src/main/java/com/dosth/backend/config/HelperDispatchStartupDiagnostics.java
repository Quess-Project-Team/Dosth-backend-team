package com.dosth.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Make a locally inactive automatic-dispatch pipeline visible without forbidding external workers. */
@Component
@ConditionalOnProperty(name = {"helper.workflows.enabled", "helper.workflows.automatic-dispatch"}, havingValue = "true")
public class HelperDispatchStartupDiagnostics implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(HelperDispatchStartupDiagnostics.class);
    private final Environment environment;

    public HelperDispatchStartupDiagnostics(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (!environment.getProperty("helper.messaging.enabled", Boolean.class, false)) {
            log.error("AUTOMATIC_DISPATCH_WORKER_REQUIRED: automatic dispatch persists outbox work, but "
                    + "helper.messaging.enabled=false disables this instance's publisher and consumer. "
                    + "Verify an active external worker for the same database, or enable the reviewed messaging "
                    + "configuration. Pending dispatch work cannot create offers without a worker.");
        } else if (!environment.getProperty("helper.messaging.consumer-enabled", Boolean.class, true)) {
            log.warn("AUTOMATIC_DISPATCH_EXTERNAL_CONSUMER_REQUIRED: the local publisher is enabled but "
                    + "helper.messaging.consumer-enabled=false. Verify an active consumer for the configured "
                    + "Helper messaging namespace; publishing alone does not create offers.");
        }
    }
}
