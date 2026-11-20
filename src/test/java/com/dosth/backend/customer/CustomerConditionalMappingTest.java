package com.dosth.backend.customer;

import com.dosth.backend.Controller.*;
import com.dosth.backend.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class CustomerConditionalMappingTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withBean(CustomerBookingService.class, () -> mock(CustomerBookingService.class))
            .withBean(CustomerNotificationService.class, () -> mock(CustomerNotificationService.class))
            .withBean(HelperDispatchService.class, () -> mock(HelperDispatchService.class))
            .withBean(HelperSchedulingService.class, () -> mock(HelperSchedulingService.class))
            .withBean(HelperJobService.class, () -> mock(HelperJobService.class))
            .withBean(HelperOvertimeService.class, () -> mock(HelperOvertimeService.class))
            .withBean(HelperFeedbackService.class, () -> mock(HelperFeedbackService.class))
            .withBean(HelperDeviceService.class, () -> mock(HelperDeviceService.class))
            .withBean(HelperBookingViewService.class, () -> mock(HelperBookingViewService.class))
            .withUserConfiguration(
                    CustomerBookingController.class,
                    CustomerBookingLifecycleController.class,
                    CustomerNotificationController.class,
                    CustomerDeviceController.class,
                    HelperWorkflowController.class
            );

    @Test
    void whenHelperWorkflowsDisabled_customerBookingLifecycleAndDeviceAreActive() {
        contextRunner
                .withPropertyValues("helper.workflows.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(CustomerBookingController.class);
                    assertThat(context).hasSingleBean(CustomerBookingLifecycleController.class);
                    assertThat(context).hasSingleBean(CustomerNotificationController.class);
                    assertThat(context).hasSingleBean(CustomerDeviceController.class);
                    assertThat(context).doesNotHaveBean(HelperWorkflowController.class);
                });
    }

    @Test
    void whenHelperWorkflowsEnabled_helperWorkflowControllerIsActive() {
        contextRunner
                .withPropertyValues("helper.workflows.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(CustomerBookingController.class);
                    assertThat(context).doesNotHaveBean(CustomerBookingLifecycleController.class);
                    assertThat(context).hasSingleBean(CustomerNotificationController.class);
                    assertThat(context).doesNotHaveBean(CustomerDeviceController.class);
                    assertThat(context).hasSingleBean(HelperWorkflowController.class);
                });
    }

    @Test
    void whenHelperWorkflowsPropertyMissing_defaultsToCustomerLifecycleAndDeviceActive() {
        contextRunner
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(CustomerBookingController.class);
                    assertThat(context).hasSingleBean(CustomerBookingLifecycleController.class);
                    assertThat(context).hasSingleBean(CustomerNotificationController.class);
                    assertThat(context).hasSingleBean(CustomerDeviceController.class);
                    assertThat(context).doesNotHaveBean(HelperWorkflowController.class);
                });
    }
}
