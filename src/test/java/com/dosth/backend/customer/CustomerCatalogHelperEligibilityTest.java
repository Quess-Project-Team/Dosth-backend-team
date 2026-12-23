package com.dosth.backend.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.service.CustomerCatalogService;
import com.dosth.backend.service.HelperEligibilityService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Helper scoped catalog policy tests; no database, Redis or provider calls. */
class CustomerCatalogHelperEligibilityTest {
    private final CustomerCatalogRepository repository = mock(CustomerCatalogRepository.class);
    private final HelperEligibilityService eligibility = mock(HelperEligibilityService.class);
    private final CustomerCatalogService catalog = new CustomerCatalogService(repository, eligibility);

    @Test void returnsOnlyRepositoryTasksAuthorizedForApprovedHelper() {
        when(repository.findCategoryById(3L)).thenReturn(List.of(new CategoryItemResponse(3L,"Cleaning",null,true,
                BigDecimal.TEN,BigDecimal.ONE,null,0)).stream().findFirst());
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        var task = new TaskItemResponse(11L,3L,"Deep clean",null,true,null,1);
        when(repository.listEligibleTasksForHelper(3L,7L)).thenReturn(List.of(task));

        assertThat(catalog.listTasks(3L,7L)).containsExactly(task);
        verify(repository).listEligibleTasksForHelper(3L,7L);
    }

    @Test void filtersHelperTasksUsingFallbackPricingAndRespectsExplicitRestrictions() {
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        CustomerCatalogService scoped = new CustomerCatalogService(repository, eligibility, fallback);
        when(repository.findCategoryById(3L)).thenReturn(List.of(new CategoryItemResponse(3L,"Cleaning",null,true,
                BigDecimal.TEN,BigDecimal.ONE,null,0)).stream().findFirst());
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true,List.of()));
        var fallbackAllowed = new TaskItemResponse(11L,3L,"Kitchen Cleaning",null,true,null,1);
        var restricted = new TaskItemResponse(12L,3L,"Restricted Task",null,true,null,2);
        when(repository.listEligibleTasksForHelper(3L,7L)).thenReturn(List.of(fallbackAllowed, restricted));
        when(fallback.isDirectBookingAvailable(eq(3L), eq(11L), any(Instant.class))).thenReturn(true);
        when(fallback.isDirectBookingAvailable(eq(3L), eq(12L), any(Instant.class))).thenReturn(false);

        assertThat(scoped.listTasks(3L,7L)).containsExactly(fallbackAllowed);
    }

    @Test void rejectsHelperWithoutCurrentKycAndDoesNotReadHelperTaskRows() {
        when(repository.findCategoryById(3L)).thenReturn(List.of(new CategoryItemResponse(3L,"Cleaning",null,true,
                BigDecimal.TEN,BigDecimal.ONE,null,0)).stream().findFirst());
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(false,List.of("KYC_NOT_APPROVED")));

        assertThatThrownBy(() -> catalog.listTasks(3L,7L))
                .isInstanceOfSatisfying(ApiException.class,error->assertThat(error.getCode()).isEqualTo("HELPER_NOT_ELIGIBLE"));
        verify(repository,never()).listEligibleTasksForHelper(3L,7L);
    }
}
