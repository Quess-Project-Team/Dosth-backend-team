package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.service.HelperMobileService;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Helper-only projections and operational state; no shared Booking or payment mutations. */
@RestController
@RequestMapping("/api/v1/helpers")
public class HelperMobileController {
    private final HelperMobileService service;
    public HelperMobileController(HelperMobileService service) { this.service = service; }

    @GetMapping("/me/profile")
    public ResponseEntity<Profile> profile(Authentication auth) { return ok(service.profile(auth)); }

    @PatchMapping("/me/profile")
    public ResponseEntity<Profile> updateProfile(Authentication auth, @Valid @RequestBody ProfileUpdate request) {
        return ok(service.updateProfile(auth, request));
    }

    @GetMapping("/me/categories")
    public ResponseEntity<Categories> categories(Authentication auth) {
        return ok(service.categories(auth));
    }

    @PutMapping("/me/categories")
    public ResponseEntity<Profile> updateCategories(Authentication auth, @Valid @RequestBody CategoriesUpdate request) {
        return ok(service.updateCategories(auth, request));
    }

    @GetMapping("/me/dashboard")
    public ResponseEntity<Dashboard> dashboard(Authentication auth) { return ok(service.dashboard(auth)); }

    @PostMapping("/availability")
    public ResponseEntity<Availability> availability(Authentication auth, @Valid @RequestBody AvailabilityRequest request) {
        return ok(service.setAvailability(auth, request));
    }

    @PostMapping("/location")
    public ResponseEntity<Availability> location(Authentication auth, @Valid @RequestBody LocationRequest request) {
        return ok(service.updateLocation(auth, request));
    }

    private static <T> ResponseEntity<T> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
