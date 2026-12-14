package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.GoogleMapsProperties;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Process-local UTC day budgets; restarts reset counters. Not Google's authoritative quota. */
@Service
public class GoogleMapsQuotaService {
    public enum Api { PLACES_NEW,GEOCODING_V4,COMPUTE_ROUTES }
    private final GoogleMapsProperties properties;private final Clock clock;
    private LocalDate day;private long minute=Long.MIN_VALUE;
    private final EnumMap<Api,Integer> budgets=new EnumMap<>(Api.class);
    private final Map<Long,Integer> users=new HashMap<>();
    public GoogleMapsQuotaService(GoogleMapsProperties properties,@Qualifier("googleMapsClock") Clock clock){this.properties=properties;this.clock=clock;}
    public synchronized void acquire(Api api,long user){
        if(user<=0)throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","An active Maps participant is required");
        var today=LocalDate.ofInstant(clock.instant(),ZoneOffset.UTC);
        if(!today.equals(day)){day=today;budgets.clear();}
        long currentMinute=Math.floorDiv(clock.instant().getEpochSecond(),60);
        if(currentMinute!=minute){minute=currentMinute;users.clear();}
        if(users.getOrDefault(user,0)>=properties.requestsPerUserPerMinute()||(!users.containsKey(user)&&users.size()>=4096))
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"MAPS_RATE_LIMIT","Maps request limit exceeded");
        if(budgets.getOrDefault(api,0)>=properties.dailyBudgetPerApi())throw new MapsProviderException(MapsProviderException.Reason.QUOTA_EXHAUSTED);
        users.merge(user,1,Integer::sum);budgets.merge(api,1,Integer::sum);
    }
}
