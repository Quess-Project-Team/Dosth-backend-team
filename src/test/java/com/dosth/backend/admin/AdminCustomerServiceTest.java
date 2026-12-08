package com.dosth.backend.admin;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminCustomerPageResponse;
import com.dosth.backend.dto.AdminCustomerResponse;
import com.dosth.backend.dto.AdminCustomerStatus;
import com.dosth.backend.dto.AdminCustomerSummaryResponse;
import com.dosth.backend.dto.AdminCustomerUpdateRequest;
import com.dosth.backend.dto.CustomerStatusSummary;
import com.dosth.backend.repository.AdminCustomerAuditRepository;
import com.dosth.backend.service.AdminCustomerService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.entity.CustomerProfile;
import com.dosth.backend.repository.CustomerProfileRepository;
import com.dosth.backend.dto.CustomerSummaryProjection;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

@ExtendWith(MockitoExtension.class)
class AdminCustomerServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private CustomerProfileRepository customerProfileRepository;

    @Mock
    private AdminCustomerAuditRepository auditRepository;

    @InjectMocks
    private AdminCustomerService service;

    @Test
    void listCustomersUsesSearchFiltersAndReturnsPageMetadata() {
        CustomerSummaryProjection result = org.mockito.Mockito.mock(CustomerSummaryProjection.class);
        when(result.getId()).thenReturn(42L);
        when(result.getFullName()).thenReturn("Test Customer");
        when(result.getPhone()).thenReturn("+910000000042");
        when(result.getEmail()).thenReturn("test.customer@example.com");
        when(result.getStatus()).thenReturn("ACTIVE");
        when(result.getRegisteredAt()).thenReturn(OffsetDateTime.parse("2026-01-02T03:04:05Z").toInstant());
        when(userRepository.searchCustomers(
                "ACTIVE",
                "test",
                null,
                null,
                "fullName",
                "ASC",
                PageRequest.of(1, 10)
        )).thenReturn(new PageImpl<>(List.of(result), PageRequest.of(1, 10), 11));

        AdminCustomerPageResponse response = service.listCustomers(
                1, 10, " test ", "active", null, null, "fullName", "asc"
        );

        assertThat(response.content()).singleElement().satisfies(customerResponse -> {
            assertThat(customerResponse.id()).isEqualTo(42L);
            assertThat(customerResponse.fullName()).isEqualTo("Test Customer");
            assertThat(customerResponse.email()).isEqualTo("test.customer@example.com");
            assertThat(customerResponse.status()).isEqualTo(AdminCustomerStatus.ACTIVE);
            assertThat(customerResponse.registeredAt())
                    .isEqualTo(OffsetDateTime.parse("2026-01-02T03:04:05Z"));
        });
        assertThat(response.page()).isEqualTo(1);
        assertThat(response.totalElements()).isEqualTo(11);
        assertThat(response.totalPages()).isEqualTo(2);
    }

    @Test
    void listCustomersMapsBlockedFilterToInternalStatusesAndResponse() {
        CustomerSummaryProjection result = org.mockito.Mockito.mock(CustomerSummaryProjection.class);
        when(result.getId()).thenReturn(43L);
        when(result.getFullName()).thenReturn("Blocked Customer");
        when(result.getPhone()).thenReturn("+910000000043");
        when(result.getStatus()).thenReturn("DEACTIVATED");
        when(result.getRegisteredAt()).thenReturn(OffsetDateTime.parse("2026-01-03T03:04:05Z").toInstant());
        when(userRepository.searchCustomers(
                "BLOCKED",
                null,
                null,
                null,
                "createdAt",
                "DESC",
                PageRequest.of(0, 20)
        )).thenReturn(new PageImpl<>(List.of(result), PageRequest.of(0, 20), 1));

        AdminCustomerPageResponse response = service.listCustomers(
                0, 20, null, " blocked ", null, null, null, null
        );

        assertThat(response.content()).singleElement().satisfies(customerResponse ->
                assertThat(customerResponse.status()).isEqualTo(AdminCustomerStatus.BLOCKED)
        );
    }

    @Test
    void getCustomerSummaryCountsActiveAndBlockedCustomers() {
        CustomerStatusSummary summary = org.mockito.Mockito.mock(CustomerStatusSummary.class);
        when(summary.getTotalCustomers()).thenReturn(10L);
        when(summary.getActiveCustomers()).thenReturn(7L);
        when(summary.getBlockedCustomers()).thenReturn(3L);
        when(userRepository.countCustomerSummary()).thenReturn(summary);

        AdminCustomerSummaryResponse response = service.getCustomerSummary();

        assertThat(response.totalCustomers()).isEqualTo(10L);
        assertThat(response.activeCustomers()).isEqualTo(7L);
        assertThat(response.blockedCustomers()).isEqualTo(3L);
    }

    @Test
    void blockAndUnblockCustomersUseStatusTransitionsAndAudit() {
        User customer = customer();
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        AtomicReference<UserStatus> status = new AtomicReference<>(UserStatus.ACTIVE);
        when(customer.getStatus()).thenAnswer(invocation -> status.get());
        doAnswer(invocation -> {
            status.set(invocation.getArgument(0));
            return null;
        }).when(customer).changeStatus(any(UserStatus.class));

        service.blockCustomer(1L, 42L);
        service.unblockCustomer(1L, 42L);

        verify(userRepository, times(2)).save(customer);
        verify(auditRepository).recordStatusChange(1L, 42L, UserStatus.ACTIVE, UserStatus.SUSPENDED);
        verify(auditRepository).recordStatusChange(1L, 42L, UserStatus.SUSPENDED, UserStatus.ACTIVE);
    }

    @Test
    void getCustomerDoesNotExposeNonCustomerUsers() {
        User helper = org.mockito.Mockito.mock(User.class);
        when(userRepository.findById(42L)).thenReturn(Optional.of(helper));
        when(helper.getRole()).thenReturn(UserRole.HELPER);

        assertThatThrownBy(() -> service.getCustomer(42L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(
                        ((ResponseStatusException) exception).getStatusCode()
                ).isEqualTo(HttpStatus.NOT_FOUND));
        verify(customerProfileRepository, never()).findById(any());
    }

    @Test
    void getCustomerReturnsNotFoundForUnknownIds() {
        when(userRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getCustomer(999L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(
                        ((ResponseStatusException) exception).getStatusCode()
                ).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void updateCustomerChangesOnlyProfileAndAuditsTheModification() {
        User customer = customer();
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        CustomerProfile profile = new CustomerProfile(42L, "Old Name");
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.of(profile));

        AdminCustomerResponse response = service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest("New Name")
        );

        assertThat(response.fullName()).isEqualTo("New Name");
        verify(customerProfileRepository).save(profile);
        verify(auditRepository).recordProfileUpdate(1L, 42L);
        verify(customer, never()).changeStatus(any());
    }

    @Test
    void updateCustomerCreatesAMissingProfile() {
        User customer = customer();
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.empty());

        AdminCustomerResponse response = service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest("New Name")
        );

        assertThat(response.fullName()).isEqualTo("New Name");
        verify(customerProfileRepository).save(any(CustomerProfile.class));
        verify(auditRepository).recordProfileUpdate(1L, 42L);
    }

    @Test
    void updateCustomerStatusPersistsAndAuditsOnlyARealTransition() {
        User customer = customer();
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        AtomicReference<UserStatus> status = new AtomicReference<>(UserStatus.ACTIVE);
        when(customer.getStatus()).thenAnswer(invocation -> status.get());
        doAnswer(invocation -> {
            status.set(invocation.getArgument(0));
            return null;
        }).when(customer).changeStatus(any(UserStatus.class));

        AdminCustomerResponse response = service.updateCustomerStatus(
                1L,
                42L,
                UserStatus.SUSPENDED
        );

        assertThat(response.status()).isEqualTo(AdminCustomerStatus.BLOCKED);
        verify(userRepository).save(customer);
        verify(auditRepository).recordStatusChange(
                1L, 42L, UserStatus.ACTIVE, UserStatus.SUSPENDED
        );
    }

    @Test
    void updateCustomerDuplicateEmailPreCheckThrows409EmailAlreadyRegistered() {
        User customer = org.mockito.Mockito.mock(User.class);
        when(customer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        CustomerProfile profile = new CustomerProfile(42L, "Old Name");
        profile.changeEmail("old@example.com");
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.of(profile));
        when(customerProfileRepository.existsByEmailIgnoreCaseAndUserIdNot("taken@example.com", 42L))
                .thenReturn(true);

        assertThatThrownBy(() -> service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest(null, "  TAKEN@Example.com ", null)
        ))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
                });
        verify(customerProfileRepository, never()).save(any());
    }

    @Test
    void updateCustomerDbConstraintViolationOnEmailMapsTo409EmailAlreadyRegistered() {
        User customer = org.mockito.Mockito.mock(User.class);
        when(customer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        CustomerProfile profile = new CustomerProfile(42L, "Old Name");
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.of(profile));
        when(customerProfileRepository.existsByEmailIgnoreCaseAndUserIdNot("race@example.com", 42L))
                .thenReturn(false);
        doThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new DuplicateKeyException("duplicate key value violates unique constraint \"uq_customer_profiles_email_lower\"")
        )).when(customerProfileRepository).flush();

        assertThatThrownBy(() -> service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest(null, "race@example.com", null)
        ))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
                });
    }

    @Test
    void updateCustomerNormalizesBareIndianPhoneAndChecksDuplicateNormalizedPhone() {
        User customer = customer();
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        CustomerProfile profile = new CustomerProfile(42L, "Existing Name");
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.of(profile));
        when(userRepository.existsByPhoneAndIdNot("+919876543210", 42L)).thenReturn(false);

        AdminCustomerResponse response = service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest(null, null, " 9876543210 ")
        );

        verify(customer).changePhone("+919876543210");
        verify(userRepository).existsByPhoneAndIdNot("+919876543210", 42L);
        verify(userRepository).save(customer);
        assertThat(response).isNotNull();
    }

    @Test
    void updateCustomerAllowsOwnCurrentPhoneInBareOrNormalizedForm() {
        User customer = customer();
        when(customer.getPhone()).thenReturn("+919876543210");
        when(userRepository.findById(42L)).thenReturn(Optional.of(customer));
        CustomerProfile profile = new CustomerProfile(42L, "Existing Name");
        when(customerProfileRepository.findById(42L)).thenReturn(Optional.of(profile));

        AdminCustomerResponse response = service.updateCustomer(
                1L,
                42L,
                new AdminCustomerUpdateRequest(null, null, " 9876543210 ")
        );

        assertThat(response.phone()).isEqualTo("+919876543210");
        verify(userRepository, never()).existsByPhoneAndIdNot(any(), any());
        verify(userRepository, never()).save(any());
        verify(auditRepository, never()).recordProfileUpdate(any(), any());
    }

    @Test
    void updateCustomerRejectsInvalidPhoneFormatsWithValidationErrorFieldError() {
        for (String invalidPhone : List.of("987654321", "98765432101", "1234567890", "abcdefghij", "98765abcde", "@#$%^&*123")) {
            assertThatThrownBy(() -> service.updateCustomer(
                    1L,
                    42L,
                    new AdminCustomerUpdateRequest(null, null, invalidPhone)
            ))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException apiEx = (ApiException) ex;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(apiEx.getMessage()).isEqualTo("Request validation failed");
                        assertThat(apiEx.getFieldErrors()).anySatisfy(fe -> {
                            assertThat(fe.field()).isEqualTo("phone");
                            assertThat(fe.message()).isEqualTo("Invalid phone number format");
                        });
                    });
        }
        verify(userRepository, never()).findById(any());
    }

    @Test
    void listCustomersRejectsUnsupportedSortFields() {
        assertThatThrownBy(() -> service.listCustomers(
                0, 20, null, null, null, null, "phone; drop table users", "ASC"
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(
                        ((ResponseStatusException) exception).getStatusCode()
                ).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void listCustomersRejectsUnsupportedStatusFilters() {
        assertThatThrownBy(() -> service.listCustomers(
                0, 20, null, "PENDING", null, null, null, null
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(
                        ((ResponseStatusException) exception).getStatusCode()
                ).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private User customer() {
        User customer = org.mockito.Mockito.mock(User.class);
        when(customer.getId()).thenReturn(42L);
        when(customer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(customer.getPhone()).thenReturn("+910000000042");
        when(customer.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(customer.getCreatedAt()).thenReturn(OffsetDateTime.parse("2026-01-02T03:04:05Z"));
        return customer;
    }
}
