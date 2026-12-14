package com.dosth.backend.maps;

import com.dosth.backend.config.GoogleMapsProperties;
import com.dosth.backend.service.*;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static com.dosth.backend.service.GoogleMapsQuotaService.Api.*;
import static org.assertj.core.api.Assertions.*;

class GoogleMapsQuotaServiceTest {
    @Test void concurrentCallsCannotExceedPerServiceBudget()throws Exception{
        var p=new GoogleMapsProperties(true,"",1000,2000,20,120);var q=new GoogleMapsQuotaService(p,Clock.systemUTC());var accepted=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(8)){var tasks=new java.util.ArrayList<Future<?>>();for(int n=0;n<100;n++)tasks.add(pool.submit(()->{try{q.acquire(PLACES_NEW,1);accepted.incrementAndGet();}catch(MapsProviderException expected){assertThat(expected.reason()).isEqualTo(MapsProviderException.Reason.QUOTA_EXHAUSTED);}}));for(var f:tasks)f.get(10,TimeUnit.SECONDS);}
        assertThat(accepted.get()).isEqualTo(20);assertThatCode(()->q.acquire(GEOCODING_V4,1)).doesNotThrowAnyException();
    }
    @Test void perUserLimitIsSharedAcrossServicesAndResetsAtUtcMinute(){
        var now=new AtomicReference<>(Instant.parse("2026-12-14T23:59:59Z"));var clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now.get();}};
        var q=new GoogleMapsQuotaService(new GoogleMapsProperties(true,"",1000,2000,1,1),clock);q.acquire(PLACES_NEW,1);
        assertThatThrownBy(()->q.acquire(COMPUTE_ROUTES,1)).hasMessage("Maps request limit exceeded");
        assertThatThrownBy(()->q.acquire(PLACES_NEW,2)).isInstanceOf(MapsProviderException.class);
        now.set(Instant.parse("2026-12-15T00:00:00Z"));assertThatCode(()->q.acquire(PLACES_NEW,1)).doesNotThrowAnyException();
    }
}
