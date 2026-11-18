package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperEarningsResponse;
import com.dosth.backend.service.EarningsService;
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

    private final EarningsService earningsService;

    public HelperEarningsController(EarningsService earningsService) {
        this.earningsService = earningsService;
    }

    @GetMapping
    public ResponseEntity<HelperEarningsResponse> getEarnings(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required=false) String period,
            @RequestParam(defaultValue="UTC") String zone
    ) {
        Long helperUserId = Long.valueOf(jwt.getSubject());
        HelperEarningsResponse response = earningsService.getHelperEarnings(helperUserId, page, size,from,to,period,zone);
        return ResponseEntity.ok(response);
    }
}
