package com.dosth.backend.users;

import java.time.OffsetDateTime;

public interface CustomerSummaryProjection {

    Long getId();

    String getFullName();

    String getPhone();

    String getStatus();

    OffsetDateTime getRegisteredAt();
}
