package com.dosth.backend.payments;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

public final class PaymentTestHelper {

    private static final AtomicLong PHONE_COUNTER = new AtomicLong(
            10000000L + ThreadLocalRandom.current().nextInt(50000000)
    );

    private PaymentTestHelper() {
    }

    public static String nextPhoneNumber() {
        return "+9170" + String.format("%08d", PHONE_COUNTER.getAndIncrement());
    }
}
