package com.dosth.backend.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;

public record AdminReportResponse(
        String type,
        OffsetDateTime generatedAt,
        DateRange range,
        String groupBy,
        Object data,
        Map<String, String> definitions
) {
    public record DateRange(
            LocalDate from,
            LocalDate to
    ) {}
}
