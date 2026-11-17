package com.dosth.backend.dto;

import java.time.Instant;

public interface CustomerSummaryProjection {

    Long getId();

    String getFullName();

    String getPhone();

    String getStatus();

    Instant getRegisteredAt();
}
