package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperEarningsResponse;
import com.dosth.backend.service.HelperLedgerReportingService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/helpers/me/earnings")
public class HelperEarningsController {

    private final HelperLedgerReportingService earningsService;

    public HelperEarningsController(HelperLedgerReportingService earningsService) {
        this.earningsService = earningsService;
    }

    @GetMapping
    public ResponseEntity<HelperEarningsResponse> getEarnings(
            org.springframework.security.core.Authentication auth,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required=false) String period,
            @RequestParam(defaultValue="UTC") String zone
    ) {
        HelperEarningsResponse response = earningsService.read(auth, page, size,from,to,period,zone);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(response);
    }
}
