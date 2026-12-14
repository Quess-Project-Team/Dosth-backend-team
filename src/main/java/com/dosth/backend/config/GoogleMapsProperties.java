package com.dosth.backend.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("google.maps")
public record GoogleMapsProperties(@DefaultValue("false") boolean enabled,
        @JsonIgnore @DefaultValue("") String apiKey,
        @DefaultValue("1000") int connectTimeoutMs,
        @DefaultValue("2000") int readTimeoutMs,
        @DefaultValue("90") int dailyBudgetPerApi,
        @DefaultValue("20") int requestsPerUserPerMinute) {
    public GoogleMapsProperties {
        if(apiKey==null)apiKey="";
        if(connectTimeoutMs<1||connectTimeoutMs>10000||readTimeoutMs<1||readTimeoutMs>10000
                ||dailyBudgetPerApi<1||dailyBudgetPerApi>10000||requestsPerUserPerMinute<1||requestsPerUserPerMinute>120)
            throw new IllegalArgumentException("Invalid bounded Maps configuration");
    }
    @Override public String toString(){return "GoogleMapsProperties[enabled="+enabled+",apiKey=REDACTED]";}
}
