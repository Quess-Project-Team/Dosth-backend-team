package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminReportResponse;
import com.dosth.backend.service.AdminReportService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/reports")
public class AdminReportController {

    private final AdminReportService adminReportService;

    public AdminReportController(AdminReportService adminReportService) {
        this.adminReportService = adminReportService;
    }

    @GetMapping
    public ResponseEntity<?> getReport(
            @RequestParam String type,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false, defaultValue = "day") String groupBy,
            @RequestParam(required = false, defaultValue = "0") @Min(0) Integer page,
            @RequestParam(required = false, defaultValue = "20") @Min(1) @Max(100) Integer size,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Long helperId,
            @RequestParam(required = false, defaultValue = "json") String format
    ) {
        if ("csv".equalsIgnoreCase(format)) {
            String csvContent = adminReportService.generateCsvReport(type, from, to, groupBy, categoryId, helperId);
            String fromStr = from != null ? from.toString() : "start";
            String toStr = to != null ? to.toString() : "end";
            String filename = "report-" + type.toLowerCase() + "-" + fromStr + "-" + toStr + ".csv";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                    .body(csvContent);
        }

        AdminReportResponse jsonReport = adminReportService.generateJsonReport(
                type, from, to, groupBy, page, size, categoryId, helperId
        );
        return ResponseEntity.ok(jsonReport);
    }
}
