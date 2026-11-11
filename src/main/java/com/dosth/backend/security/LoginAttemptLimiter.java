package com.dosth.backend.security;

public interface LoginAttemptLimiter {

    void consume(String normalizedUsername, String clientIp);

}
