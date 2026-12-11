package com.dosth.backend.service;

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
import com.dosth.backend.validation.IndianPinCodeValidator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

@Service
public class CustomerAddressService {

    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("[\\p{Zs}\\s]+");
    private static final Pattern CITY_PATTERN = Pattern.compile("^(?=.*\\p{L})[\\p{L}\\p{M} .'-]{2,100}$");

    private final CustomerAddressRepository addressRepository;
    private final UserRepository userRepository;

    public CustomerAddressService(
            CustomerAddressRepository addressRepository,
            UserRepository userRepository
    ) {
        this.addressRepository = addressRepository;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public List<AddressResponse> listAddresses(Long customerId) {
        validateCustomer(customerId);
        return addressRepository.findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(customerId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public AddressResponse createAddress(Long customerId, AddressRequest request) {
        validateCustomer(customerId);
        validateCoordinates(request.latitude(), request.longitude());
        NormalizedCityAndPostalCode normalized =
                normalizeAndValidateCityAndPostalCode(request.city(), request.postalCode());

        boolean shouldBeDefault = Boolean.TRUE.equals(request.isDefault());
        if (addressRepository.countByCustomerId(customerId) == 0) {
            shouldBeDefault = true;
        }

        if (shouldBeDefault) {
            addressRepository.clearDefaultAddresses(customerId);
        }

        CustomerAddress address = new CustomerAddress(
                customerId,
                request.label().trim().toUpperCase(java.util.Locale.ROOT),
                request.addressLine1().trim(),
                request.addressLine2() != null ? request.addressLine2().trim() : null,
                request.landmark() != null ? request.landmark().trim() : null,
                normalized.city(),
                normalized.postalCode(),
                request.latitude(),
                request.longitude(),
                shouldBeDefault,
                request.bookingInstructions() != null ? request.bookingInstructions().trim() : null
        );

        CustomerAddress saved = addressRepository.save(address);
        return toResponse(saved);
    }

    @Transactional
    public AddressResponse updateAddress(Long customerId, Long addressId, AddressRequest request) {
        validateCustomer(customerId);
        validateCoordinates(request.latitude(), request.longitude());
        NormalizedCityAndPostalCode normalized =
                normalizeAndValidateCityAndPostalCode(request.city(), request.postalCode());

        CustomerAddress address = addressRepository.findByIdAndCustomerId(addressId, customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ADDRESS_NOT_FOUND", "Saved address not found"));

        boolean shouldBeDefault = Boolean.TRUE.equals(request.isDefault());
        if (shouldBeDefault && !address.isDefault()) {
            addressRepository.clearDefaultAddresses(customerId);
        }

        address.setLabel(request.label().trim().toUpperCase(java.util.Locale.ROOT));
        address.setAddressLine1(request.addressLine1().trim());
        address.setAddressLine2(request.addressLine2() != null ? request.addressLine2().trim() : null);
        address.setLandmark(request.landmark() != null ? request.landmark().trim() : null);
        address.setCity(normalized.city());
        address.setPostalCode(normalized.postalCode());
        address.setLatitude(request.latitude());
        address.setLongitude(request.longitude());
        address.setDefault(shouldBeDefault || address.isDefault());
        address.setBookingInstructions(request.bookingInstructions() != null ? request.bookingInstructions().trim() : null);

        CustomerAddress saved = addressRepository.save(address);
        return toResponse(saved);
    }

    @Transactional
    public void deleteAddress(Long customerId, Long addressId) {
        validateCustomer(customerId);
        CustomerAddress address = addressRepository.findByIdAndCustomerId(addressId, customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ADDRESS_NOT_FOUND", "Saved address not found"));

        addressRepository.delete(address);
    }

    private void validateCustomer(Long customerId) {
        if (customerId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }

        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found"));

        if (user.getRole() != UserRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers may manage saved addresses");
        }

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Customer account is not active");
        }
    }

    private NormalizedCityAndPostalCode normalizeAndValidateCityAndPostalCode(
            String rawCity,
            String rawPostalCode
    ) {
        List<ApiFieldError> fieldErrors = new ArrayList<>();

        String normalizedCity = rawCity == null
                ? ""
                : WHITESPACE_PATTERN.matcher(rawCity.trim()).replaceAll(" ");
        if (!CITY_PATTERN.matcher(normalizedCity).matches()) {
            fieldErrors.add(new ApiFieldError("city", "Invalid city name"));
        }

        String normalizedPostalCode = rawPostalCode == null
                ? ""
                : WHITESPACE_PATTERN.matcher(rawPostalCode.trim()).replaceAll("");
        if (!IndianPinCodeValidator.hasValidFormat(normalizedPostalCode)
                || !IndianPinCodeValidator.isValid(normalizedPostalCode)) {
            fieldErrors.add(new ApiFieldError("postalCode", "Invalid 6-digit Indian postal code"));
        }

        if (!fieldErrors.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    fieldErrors
            );
        }

        return new NormalizedCityAndPostalCode(normalizedCity, normalizedPostalCode);
    }

    private record NormalizedCityAndPostalCode(String city, String postalCode) {}

    private void validateCoordinates(BigDecimal latitude, BigDecimal longitude) {
        if (latitude == null || latitude.compareTo(new BigDecimal("-90")) < 0 || latitude.compareTo(new BigDecimal("90")) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Latitude must be between -90 and 90");
        }
        if (longitude == null || longitude.compareTo(new BigDecimal("-180")) < 0 || longitude.compareTo(new BigDecimal("180")) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Longitude must be between -180 and 180");
        }
    }

    private AddressResponse toResponse(CustomerAddress address) {
        return new AddressResponse(
                address.getId(),
                address.getCustomerId(),
                address.getLabel(),
                address.getAddressLine1(),
                address.getAddressLine2(),
                address.getLandmark(),
                address.getCity(),
                address.getPostalCode(),
                address.getLatitude(),
                address.getLongitude(),
                address.isDefault(),
                address.getBookingInstructions(),
                address.getCreatedAt(),
                address.getUpdatedAt()
        );
    }
}
