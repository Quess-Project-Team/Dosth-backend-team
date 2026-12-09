package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileUpdateRequest;
import com.dosth.backend.entity.CustomerProfile;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.AdminCustomerAuditRepository;
import com.dosth.backend.repository.CustomerProfileRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.CustomerProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CustomerProfileServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private CustomerProfileRepository profileRepository;

    @Mock
    private AdminCustomerAuditRepository auditRepository;

    @InjectMocks
    private CustomerProfileService profileService;

    private User activeCustomer;
    private CustomerProfile existingProfile;

    @BeforeEach
    void setUp() {
        activeCustomer = mock(User.class);
        existingProfile = new CustomerProfile(101L, "Ravi Kumar");
    }

    @Test
    void getProfileReturnsCustomerData() {
        when(activeCustomer.getId()).thenReturn(101L);
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(activeCustomer.getPhone()).thenReturn("+919876543210");
        when(activeCustomer.getCreatedAt()).thenReturn(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(profileRepository.findById(101L)).thenReturn(Optional.of(existingProfile));

        CustomerProfileResponse response = profileService.getProfile(101L);

        assertThat(response.id()).isEqualTo(101L);
        assertThat(response.fullName()).isEqualTo("Ravi Kumar");
        assertThat(response.phone()).isEqualTo("+919876543210");
    }

    @Test
    void updateProfileModifiesFullNameAndAudits() {
        when(activeCustomer.getId()).thenReturn(101L);
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(activeCustomer.getPhone()).thenReturn("+919876543210");
        when(activeCustomer.getCreatedAt()).thenReturn(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(profileRepository.findById(101L)).thenReturn(Optional.of(existingProfile));

        CustomerProfileResponse response = profileService.updateProfile(101L, new CustomerProfileUpdateRequest("Ravi K"));

        assertThat(response.fullName()).isEqualTo("Ravi K");
        verify(profileRepository).save(existingProfile);
        verify(activeCustomer).markUpdated();
        verify(auditRepository).recordProfileUpdate(101L, 101L);
    }

    @Test
    void getProfileRejectsNonCustomerRole() {
        User helper = mock(User.class);
        when(helper.getRole()).thenReturn(UserRole.HELPER);
        when(userRepository.findById(202L)).thenReturn(Optional.of(helper));

        assertThatThrownBy(() -> profileService.getProfile(202L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void getProfileRejectsSuspendedCustomer() {
        User suspended = mock(User.class);
        when(suspended.getRole()).thenReturn(UserRole.CUSTOMER);
        when(suspended.getStatus()).thenReturn(UserStatus.SUSPENDED);
        when(userRepository.findById(303L)).thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> profileService.getProfile(303L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void updateProfileRejectsSpecialCharactersAndDigitsAndNormalizesValidSpaces() {
        for (String invalidName : java.util.List.of("@#$%^", "12345", "John@Doe", "   ")) {
            assertThatThrownBy(() -> profileService.updateProfile(101L, new CustomerProfileUpdateRequest(invalidName)))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> {
                        ApiException ex = (ApiException) e;
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(ex.getFieldErrors()).anyMatch(fe -> "fullName".equals(fe.field()));
                    });
        }
        verify(profileRepository, never()).save(any());

        when(activeCustomer.getId()).thenReturn(101L);
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(activeCustomer.getPhone()).thenReturn("+919876543210");
        when(activeCustomer.getCreatedAt()).thenReturn(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(profileRepository.findById(101L)).thenReturn(Optional.of(existingProfile));

        CustomerProfileResponse response = profileService.updateProfile(
                101L,
                new CustomerProfileUpdateRequest("  Demo   Test   Customer  ")
        );
        assertThat(response.fullName()).isEqualTo("Demo Test Customer");
    }
}
