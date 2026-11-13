package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public interface CustomerSummaryProjection {

    Long getId();

    String getFullName();

    String getPhone();

    String getStatus();

    OffsetDateTime getRegisteredAt();
}
