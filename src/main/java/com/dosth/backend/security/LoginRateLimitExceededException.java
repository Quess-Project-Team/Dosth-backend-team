package com.dosth.backend.security;

public class LoginRateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    public LoginRateLimitExceededException(long retryAfterSeconds) {
        this(retryAfterSeconds, "Too many login attempts. Try again later.");
    }

    public LoginRateLimitExceededException(long retryAfterSeconds, String message) {
        super(message != null && !message.isBlank() ? message : "Too many login attempts. Try again later.");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
