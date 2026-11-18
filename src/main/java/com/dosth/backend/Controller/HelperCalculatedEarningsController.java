package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperMobileDtos.EarningsPage;
import com.dosth.backend.service.HelperMobileService;
import java.time.LocalDate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Standalone fallback. Classpath detection avoids component-registration-order races with PR #10. */
@RestController
@ConditionalOnMissingClass("com.dosth.backend.Controller.HelperEarningsController")
@RequestMapping("/api/v1/helpers/me/earnings")
public class HelperCalculatedEarningsController {
    private final HelperMobileService service;
    public HelperCalculatedEarningsController(HelperMobileService service) { this.service = service; }
    @GetMapping
    public ResponseEntity<EarningsPage> earnings(Authentication auth,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.earnings(auth,from,to,page,size));
    }
}
