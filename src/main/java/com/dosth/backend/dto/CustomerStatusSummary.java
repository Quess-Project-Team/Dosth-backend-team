package com.dosth.backend.dto;

public interface CustomerStatusSummary {

    Long getTotalCustomers();

    Long getActiveCustomers();

    Long getBlockedCustomers();
}
