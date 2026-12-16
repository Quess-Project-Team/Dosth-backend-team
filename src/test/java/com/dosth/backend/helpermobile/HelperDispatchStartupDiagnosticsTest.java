package com.dosth.backend.helpermobile;

import com.dosth.backend.config.HelperDispatchStartupDiagnostics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class HelperDispatchStartupDiagnosticsTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(HelperDispatchStartupDiagnostics.class);

    @Test void automaticDispatchWithoutMessagingReportsTheMissingWorker(CapturedOutput output) {
        context.withPropertyValues("helper.workflows.enabled=true", "helper.workflows.automatic-dispatch=true")
                .run(c -> {
                    assertThat(c).hasNotFailed(); // An independently deployed worker remains supported.
                    c.getBean(HelperDispatchStartupDiagnostics.class).run(new DefaultApplicationArguments());
                    assertThat(output).contains("AUTOMATIC_DISPATCH_WORKER_REQUIRED", "cannot create offers");
                });
    }

    @Test void publisherOnlyInstanceExplainsItsExternalConsumerDependency(CapturedOutput output) {
        context.withPropertyValues("helper.workflows.enabled=true", "helper.workflows.automatic-dispatch=true",
                        "helper.messaging.enabled=true", "helper.messaging.consumer-enabled=false")
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    c.getBean(HelperDispatchStartupDiagnostics.class).run(new DefaultApplicationArguments());
                    assertThat(output).contains("AUTOMATIC_DISPATCH_EXTERNAL_CONSUMER_REQUIRED");
                });
    }

    @Test void completeLocalMessagingConfigurationHasNoMissingWorkerDiagnostic(CapturedOutput output) {
        context.withPropertyValues("helper.workflows.enabled=true", "helper.workflows.automatic-dispatch=true",
                        "helper.messaging.enabled=true")
                .run(c -> {
                    c.getBean(HelperDispatchStartupDiagnostics.class).run(new DefaultApplicationArguments());
                    assertThat(output).doesNotContain("AUTOMATIC_DISPATCH_WORKER_REQUIRED", "AUTOMATIC_DISPATCH_EXTERNAL_CONSUMER_REQUIRED");
                });
    }

    @Test void manualAndDisabledWorkflowModesKeepTheirExistingBehavior() {
        context.withPropertyValues("helper.workflows.enabled=true", "helper.workflows.automatic-dispatch=false")
                .run(c -> assertThat(c).doesNotHaveBean(HelperDispatchStartupDiagnostics.class));
        context.withPropertyValues("helper.workflows.enabled=false", "helper.workflows.automatic-dispatch=true")
                .run(c -> assertThat(c).doesNotHaveBean(HelperDispatchStartupDiagnostics.class));
    }
}
