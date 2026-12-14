package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** Contains only a fixed reason; never retains upstream bodies, URLs, headers or causes. */
public final class MapsProviderException extends ApiException {
    public enum Reason { FEATURE_DISABLED,MISSING_CREDENTIAL,INVALID_CREDENTIAL,UNSUPPORTED_OPERATION,
        HTTP_401,HTTP_403,HTTP_429,HTTP_5XX,PROVIDER_UNAVAILABLE,NETWORK_TIMEOUT,TLS_FAILURE,DNS_FAILURE,
        EMPTY_RESULT,MALFORMED_RESPONSE,QUOTA_EXHAUSTED }
    private final Reason reason;
    public MapsProviderException(Reason reason){super(HttpStatus.SERVICE_UNAVAILABLE,"MAPS_"+reason.name(),"Maps provider unavailable: "+reason.name());this.reason=reason;}
    public Reason reason(){return reason;}
}
