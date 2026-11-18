package com.dosth.backend.service.gateway;

import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

public class PaymentGatewayUnavailableException extends ApiException {

    public PaymentGatewayUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_GATEWAY_UNAVAILABLE", message);
    }

    public PaymentGatewayUnavailableException(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_GATEWAY_UNAVAILABLE", message);
        initCause(cause);
    }
}
