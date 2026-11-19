package com.dosth.backend.service;

import java.time.Instant;

/** Customer Booking adapter only. No production provider is installed by the Helper module. */
public interface HelperJobOtpDelivery {
    void deliver(long customerId,long bookingId,String code,Instant expiresAt);
}
