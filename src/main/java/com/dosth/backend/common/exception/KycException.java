package com.dosth.backend.common.exception;
import java.util.Map;
import org.springframework.http.HttpStatus;
/** Messages/field errors must be fixed safe strings, never rejected values or file paths. */
public class KycException extends RuntimeException {
    private final HttpStatus status;
    private final Map<String,String> errors;
    public KycException(HttpStatus status,String message) { this(status,message,Map.of()); }
    public KycException(HttpStatus status,String message,Map<String,String> errors) {
        super(message);this.status=status;this.errors=Map.copyOf(errors);
    }
    public HttpStatus status() { return status; }
    public Map<String,String> errors() { return errors; }
    public static KycException invalid(Map<String,String> errors) {
        return new KycException(HttpStatus.BAD_REQUEST,"KYC validation failed",errors);
    }
    public static KycException conflict() { return new KycException(HttpStatus.CONFLICT,"KYC state or version changed; refresh and retry"); }
    public static KycException unavailable() { return new KycException(HttpStatus.SERVICE_UNAVAILABLE,"KYC document storage is unavailable"); }
}
