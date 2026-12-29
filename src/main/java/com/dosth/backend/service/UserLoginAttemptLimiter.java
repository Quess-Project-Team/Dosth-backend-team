package com.dosth.backend.service;

public interface UserLoginAttemptLimiter {

    void consume(String normalizedUsername, String clientIp);

    default void consume(String surface, String identifier, String clientIp) {
        consume(identifier, clientIp);
    }

    default void recordSuccess(String normalizedUsername, String clientIp) {
    }

    default void recordSuccess(String surface, String identifier, String clientIp) {
        recordSuccess(identifier, clientIp);
    }

}
