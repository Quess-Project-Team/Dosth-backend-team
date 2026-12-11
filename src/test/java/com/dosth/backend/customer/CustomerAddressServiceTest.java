package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.dto.CustomerMobileDtos.AddressRequest;
import com.dosth.backend.dto.CustomerMobileDtos.AddressResponse;
import com.dosth.backend.entity.CustomerAddress;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.CustomerAddressRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.CustomerAddressService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CustomerAddressServiceTest {

    @Mock
    private CustomerAddressRepository addressRepository;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private CustomerAddressService addressService;

    private User activeCustomer;

    @BeforeEach
    void setUp() {
        activeCustomer = mock(User.class);
        when(activeCustomer.getRole()).thenReturn(UserRole.CUSTOMER);
        when(activeCustomer.getStatus()).thenReturn(UserStatus.ACTIVE);
    }

    @Test
    void createAddressSetsDefaultIfFirstAddress() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(addressRepository.countByCustomerId(101L)).thenReturn(0L);

        AddressRequest request = new AddressRequest(
                "HOME",
                "123 MG Road",
                "Apt 4B",
                "Near Metro",
                "Bengaluru",
                "560001",
                new BigDecimal("12.9716"),
                new BigDecimal("77.5946"),
                false, // Requesting false, but it's the first address so should become default
                "Ring bell"
        );

        when(addressRepository.save(any(CustomerAddress.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AddressResponse response = addressService.createAddress(101L, request);

        assertThat(response.label()).isEqualTo("HOME");
        assertThat(response.isDefault()).isTrue();
        verify(addressRepository).clearDefaultAddresses(101L);
    }

    @Test
    void createAddressRejectsInvalidCoordinates() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        AddressRequest request = new AddressRequest(
                "HOME", "Line 1", null, null, "City", "123456",
                new BigDecimal("95.0"), // Invalid lat > 90
                new BigDecimal("77.0"),
                false, null
        );

        assertThatThrownBy(() -> addressService.createAddress(101L, request))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void updateAddressRejectsDifferentCustomer() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(addressRepository.findByIdAndCustomerId(999L, 101L)).thenReturn(Optional.empty());

        AddressRequest request = new AddressRequest(
                "WORK", "Tech Park", null, null, "Bengaluru", "560100",
                new BigDecimal("12.9352"), new BigDecimal("77.6245"),
                true, null
        );

        assertThatThrownBy(() -> addressService.updateAddress(101L, 999L, request))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void deleteAddressRemovesCustomerAddress() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        CustomerAddress address = mock(CustomerAddress.class);
        when(addressRepository.findByIdAndCustomerId(10L, 101L)).thenReturn(Optional.of(address));

        addressService.deleteAddress(101L, 10L);

        verify(addressRepository).delete(address);
    }

    @Test
    void createAddressRejectsInvalidCities() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        for (String invalidCity : List.of("123456", "12345", "A1", "@#$%", "B")) {
            AddressRequest request = addressRequest(invalidCity, "560001");

            assertThatThrownBy(() -> addressService.createAddress(101L, request))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> {
                        ApiException apiEx = (ApiException) e;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(apiEx.getMessage()).isEqualTo("Request validation failed");
                        assertThat(apiEx.getFieldErrors()).containsExactly(
                                new ApiFieldError("city", "Invalid city name")
                        );
                    });
        }
        verify(addressRepository, never()).save(any());
    }

    @Test
    void createAddressAcceptsAndNormalizesValidCities() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(addressRepository.countByCustomerId(101L)).thenReturn(1L);
        when(addressRepository.save(any(CustomerAddress.class))).thenAnswer(invocation -> invocation.getArgument(0));

        for (String validCity : List.of("Bengaluru", "Navi Mumbai", "St. John's", "Dehradun-Doon", "பெங்களூர்")) {
            AddressResponse response = addressService.createAddress(101L, addressRequest(validCity, "560001"));
            assertThat(response.city()).isEqualTo(validCity);
        }

        AddressResponse trimmed = addressService.createAddress(101L, addressRequest("  Bengaluru  ", "560001"));
        assertThat(trimmed.city()).isEqualTo("Bengaluru");

        AddressResponse collapsed = addressService.createAddress(101L, addressRequest("Navi   Mumbai", "560001"));
        assertThat(collapsed.city()).isEqualTo("Navi Mumbai");
    }

    @Test
    void createAddressRejectsInvalidPostalCodes() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        for (String invalidPostal : List.of("6000537", "ABCDEF", "56001", "060001", "5600a1", "111111", "123456", "912345")) {
            AddressRequest request = addressRequest("Bengaluru", invalidPostal);

            assertThatThrownBy(() -> addressService.createAddress(101L, request))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> {
                        ApiException apiEx = (ApiException) e;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(apiEx.getMessage()).isEqualTo("Request validation failed");
                        assertThat(apiEx.getFieldErrors()).containsExactly(
                                new ApiFieldError("postalCode", "Invalid 6-digit Indian postal code")
                        );
                    });
        }
        verify(addressRepository, never()).save(any());
    }

    @Test
    void updateAddressRejectsRepeatedSequentialAndNinePrefixedPostalCodes() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        for (String invalidPostal : List.of("111111", "123456", "912345")) {
            assertThatThrownBy(() -> addressService.updateAddress(101L, 10L, addressRequest("Bengaluru", invalidPostal)))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> {
                        ApiException apiEx = (ApiException) e;
                        assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(apiEx.getMessage()).isEqualTo("Request validation failed");
                        assertThat(apiEx.getFieldErrors()).containsExactly(
                                new ApiFieldError("postalCode", "Invalid 6-digit Indian postal code")
                        );
                    });
        }
        verify(addressRepository, never()).save(any());
    }

    @Test
    void createAddressNormalizesValidPostalCodes() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));
        when(addressRepository.countByCustomerId(101L)).thenReturn(1L);
        when(addressRepository.save(any(CustomerAddress.class))).thenAnswer(invocation -> invocation.getArgument(0));

        for (String validPostal : List.of("560001", " 560001 ", "560 001")) {
            AddressResponse response = addressService.createAddress(101L, addressRequest("Bengaluru", validPostal));
            assertThat(response.postalCode()).isEqualTo("560001");
        }
    }

    @Test
    void createAddressCollectsBothCityAndPostalCodeErrors() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        assertThatThrownBy(() -> addressService.createAddress(101L, addressRequest("123456", "ABCDEF")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiEx = (ApiException) e;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(apiEx.getFieldErrors()).containsExactly(
                            new ApiFieldError("city", "Invalid city name"),
                            new ApiFieldError("postalCode", "Invalid 6-digit Indian postal code")
                    );
                });
        verify(addressRepository, never()).save(any());
    }

    @Test
    void updateAddressRejectsInvalidCityAndPostalCodeWithoutSaving() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(activeCustomer));

        assertThatThrownBy(() -> addressService.updateAddress(101L, 10L, addressRequest("123456", "6000537")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException apiEx = (ApiException) e;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(apiEx.getFieldErrors()).hasSize(2);
                });
        verify(addressRepository, never()).save(any());
    }

    private AddressRequest addressRequest(String city, String postalCode) {
        return new AddressRequest(
                "HOME",
                "123 MG Road",
                null,
                null,
                city,
                postalCode,
                new BigDecimal("12.9716"),
                new BigDecimal("77.5946"),
                false,
                null
        );
    }
}
