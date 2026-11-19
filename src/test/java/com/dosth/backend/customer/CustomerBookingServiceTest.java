package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.CustomerBookingRepository;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.CustomerBookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CustomerBookingServiceTest {

    @Mock
    private CustomerBookingRepository bookingRepository;

    @Mock
    private CustomerCatalogRepository catalogRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PaymentProperties paymentProperties;

    @InjectMocks
    private CustomerBookingService bookingService;

    private User activeCustomer;
    private CategoryFormConfigResponse config;

    @BeforeEach
    void setUp() {
        activeCustomer = mock(User.class);

        config = new CategoryFormConfigResponse(
                1L, "Cleaning",
                new BigDecimal("300.00"),
                new BigDecimal("2.00"),
                new BigDecimal("10.00"),
                true, true
        );
    }

    private void stubActiveCustomer() {
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
    }

    @Test
    void estimatePriceCalculatesBasePriceFeeAndTaxAccurately() {
        when(catalogRepository.getCategoryFormConfig(1L)).thenReturn(Optional.of(config));
        PaymentProperties.Fee fee = new PaymentProperties.Fee();
        fee.setEstimatePercent(new BigDecimal("2.00"));
        fee.setGstPercentOnFee(new BigDecimal("18.00"));
        when(paymentProperties.getFee()).thenReturn(fee);

        BookingEstimateRequest request = new BookingEstimateRequest(
                1L, List.of(10L, 11L),
                new BigDecimal("12.9716"), new BigDecimal("77.5946"),
                "MG Road", null,
                new BigDecimal("2.00") // 2 hours
        );

        BookingEstimateResponse response = bookingService.estimatePrice(request);

        // basePrice = 300 * 2 = 600.00
        // fee = 600 * 2% = 12.00
        // tax = 12 * 18% = 2.16
        // total = 614.16
        assertThat(response.basePrice()).isEqualByComparingTo("600.00");
        assertThat(response.feeAmount()).isEqualByComparingTo("12.00");
        assertThat(response.taxAmount()).isEqualByComparingTo("2.16");
        assertThat(response.totalEstimate()).isEqualByComparingTo("614.16");
    }

    @Test
    void createBookingPersistsBookingDetails() {
        stubActiveCustomer();
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(catalogRepository.getCategoryFormConfig(1L)).thenReturn(Optional.of(config));
        PaymentProperties.Fee fee = new PaymentProperties.Fee();
        fee.setEstimatePercent(new BigDecimal("2.00"));
        fee.setGstPercentOnFee(new BigDecimal("18.00"));
        when(paymentProperties.getFee()).thenReturn(fee);

        when(bookingRepository.insertBooking(
                eq(101L), eq(1L), eq("INSTANT"), anyString(),
                any(BigDecimal.class), any(BigDecimal.class), eq(null),
                any(BigDecimal.class), any(BigDecimal.class), any(BigDecimal.class),
                any(BigDecimal.class), any(BigDecimal.class), anyList()
        )).thenReturn(505L);

        CustomerBookingDetailResponse detail = new CustomerBookingDetailResponse(
                505L, 101L, null, null, null,
                1L, "Cleaning", "INSTANT", "SEARCHING",
                "123 Street", 12.9716, 77.5946,
                null, new BigDecimal("2.00"), new BigDecimal("300.00"), new BigDecimal("614.16"),
                null, null, OffsetDateTime.now()
        );
        when(bookingRepository.findById(505L)).thenReturn(Optional.of(detail));

        CustomerBookingCreateRequest request = new CustomerBookingCreateRequest(
                1L, List.of(10L), "123 Street",
                new BigDecimal("12.9716"), new BigDecimal("77.5946"),
                null, new BigDecimal("2.00"), "Handle with care"
        );

        CustomerBookingDetailResponse response = bookingService.createBooking(101L, request);

        assertThat(response.id()).isEqualTo(505L);
        assertThat(response.status()).isEqualTo("SEARCHING");
    }

    @Test
    void getBookingDetailsRejectsUnauthorizedCustomer() {
        stubActiveCustomer();
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        CustomerBookingDetailResponse detail = new CustomerBookingDetailResponse(
                505L, 999L, null, null, null, // Belongs to customer 999
                1L, "Cleaning", "INSTANT", "SEARCHING",
                "123 Street", 12.9716, 77.5946,
                null, new BigDecimal("2.00"), new BigDecimal("300.00"), new BigDecimal("614.16"),
                null, null, OffsetDateTime.now()
        );
        when(bookingRepository.findById(505L)).thenReturn(Optional.of(detail));

        assertThatThrownBy(() -> bookingService.getBookingDetails(101L, 505L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void cancelBookingRejectsStartedBooking() {
        stubActiveCustomer();
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        CustomerBookingDetailResponse detail = new CustomerBookingDetailResponse(
                505L, 101L, 201L, "Helper One", "+919876543211",
                1L, "Cleaning", "INSTANT", "STARTED", // STARTED cannot be cancelled by customer directly
                "123 Street", 12.9716, 77.5946,
                null, new BigDecimal("2.00"), new BigDecimal("300.00"), new BigDecimal("614.16"),
                OffsetDateTime.now().minusHours(1), null, OffsetDateTime.now()
        );
        when(bookingRepository.findById(505L)).thenReturn(Optional.of(detail));

        assertThatThrownBy(() -> bookingService.cancelBooking(101L, 505L, new BookingCancellationRequest("Changed mind")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }
}
