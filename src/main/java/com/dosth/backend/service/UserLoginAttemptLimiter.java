package com.dosth.backend.service;

public interface UserLoginAttemptLimiter {

    void consume(String normalizedUsername, String clientIp);

}
