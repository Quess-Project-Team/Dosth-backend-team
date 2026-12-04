package com.dosth.backend.service;

public interface LoginAttemptLimiter {

    void consume(String normalizedUsername, String clientIp);

    default void recordSuccess(String normalizedUsername, String clientIp) {
    }

}
