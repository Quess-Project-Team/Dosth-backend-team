package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.AddressRequest;
import com.dosth.backend.dto.CustomerMobileDtos.AddressResponse;
import com.dosth.backend.service.CustomerAddressService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/me/addresses")
public class CustomerAddressController {

    private final CustomerAddressService addressService;

    public CustomerAddressController(CustomerAddressService addressService) {
        this.addressService = addressService;
    }

    @GetMapping
    public ResponseEntity<List<AddressResponse>> listAddresses(@AuthenticationPrincipal Jwt jwt) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(addressService.listAddresses(customerId));
    }

    @PostMapping
    public ResponseEntity<AddressResponse> createAddress(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AddressRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.status(HttpStatus.CREATED).body(addressService.createAddress(customerId, request));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<AddressResponse> updateAddress(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @Valid @RequestBody AddressRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(addressService.updateAddress(customerId, id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteAddress(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        addressService.deleteAddress(customerId, id);
        return ResponseEntity.noContent().build();
    }
}
