package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerNotificationResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.DeviceRegistrationRequest;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.CustomerNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomerNotificationServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private CustomerNotificationService notificationService;

    private User activeCustomer;

    @BeforeEach
    void setUp() {
        activeCustomer = mock(User.class);
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
    }

    @Test
    void listNotificationsReturnsPaginatedResults() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), eq(101L))).thenReturn(1L);

        CustomerNotificationResponse notif = new CustomerNotificationResponse(
                1L, 505L, "booking.assigned", "PUSH", "SENT", OffsetDateTime.now()
        );
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(101L), eq(20), eq(0L)))
                .thenReturn(List.of(notif));

        CustomerPageResponse<CustomerNotificationResponse> response = notificationService.listNotifications(101L, 0, 20);

        assertThat(response.totalElements()).isEqualTo(1L);
        assertThat(response.content()).hasSize(1);
        assertThat(response.content().getFirst().eventType()).isEqualTo("booking.assigned");
    }

    @Test
    void registerDeviceRejectsInvalidInstallationId() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        DeviceRegistrationRequest request = new DeviceRegistrationRequest("ANDROID", "token123", true);

        assertThatThrownBy(() -> notificationService.registerDevice(101L, "short", request))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
