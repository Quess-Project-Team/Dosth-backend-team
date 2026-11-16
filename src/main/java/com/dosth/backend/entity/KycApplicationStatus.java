package com.dosth.backend.entity;
public enum KycApplicationStatus {
    DRAFT, SUBMITTED, IN_REVIEW, APPROVED, REJECTED;
    public boolean editable() { return this == DRAFT || this == REJECTED; }
}
