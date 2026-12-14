package com.dosth.backend.maps;

import com.dosth.backend.service.*;
import com.dosth.backend.dto.MapsDtos.*;
import com.dosth.backend.service.BookingRouteSnapshotService.Snapshot;
import com.dosth.backend.common.exception.ApiException;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class BookingRouteServiceTest {
    final Instant now=Instant.parse("2026-12-14T10:00:00Z");
    final BookingRouteSnapshotService snapshots=mock(BookingRouteSnapshotService.class);
    final GoogleMapsClient google=mock(GoogleMapsClient.class);
    final BookingRouteService service=new BookingRouteService(snapshots,google,Clock.fixed(now,ZoneOffset.UTC));
    Snapshot snapshot(int generation,long helper,String state){return new Snapshot(1,helper,generation,state,new Coordinates(20.,85.),new Coordinates(20.01,85.01),now.minusSeconds(5),now.plusSeconds(55),1500);}
    @Test void roadRouteNormalized(){var s=snapshot(2,3,"EN_ROUTE");when(snapshots.capture(null,7)).thenReturn(s);when(google.route(1,s.origin(),s.destination())).thenReturn(new RoadRoute(2000,300,"encoded"));var result=service.route(null,7);assertEquals("ROAD",result.distanceType());assertEquals(300.,result.durationSeconds());assertEquals(2,result.assignmentGeneration());assertNull(result.degradedReason());verify(snapshots,times(2)).capture(null,7);}
    @ParameterizedTest @EnumSource(MapsProviderException.Reason.class) void everyProviderFailureFallsBackWithoutEta(MapsProviderException.Reason reason){var s=snapshot(2,3,"ASSIGNED");when(snapshots.capture(null,7)).thenReturn(s);when(google.route(anyLong(),any(),any())).thenThrow(new MapsProviderException(reason));var r=service.route(null,7);assertEquals("POSTGIS",r.provider());assertEquals("STRAIGHT_LINE",r.distanceType());assertEquals(1500,r.distanceMeters());assertNull(r.durationSeconds());assertNull(r.encodedPolyline());assertEquals(reason.name(),r.degradedReason());}
    @Test void formerHelperDeniedBeforeNetwork(){when(snapshots.capture(null,7)).thenThrow(HelperWorkflowActor.denied());assertThrows(ApiException.class,()->service.route(null,7));verifyNoInteractions(google);}
    @Test void formerHelperDeniedAfterNetwork(){var s=snapshot(1,3,"ASSIGNED");when(snapshots.capture(null,7)).thenReturn(s).thenThrow(HelperWorkflowActor.denied());assertThrows(ApiException.class,()->service.route(null,7));}
    @Test void cancellationRejectedAfterNetwork(){when(snapshots.capture(null,7)).thenReturn(snapshot(1,3,"ASSIGNED")).thenThrow(BookingRouteSnapshotService.conflict("MAPS_BOOKING_STATE"));assertThrows(ApiException.class,()->service.route(null,7));}
    @Test void noExternalWorkInCallerTransaction(){TransactionSynchronizationManager.setActualTransactionActive(true);try{assertThrows(ApiException.class,()->service.route(null,7));verifyNoInteractions(snapshots,google);}finally{TransactionSynchronizationManager.clear();}}
    @Test void locationCannotExpireDuringNetwork(){var original=snapshot(1,3,"ASSIGNED");var expired=new Snapshot(1,3,1,"ASSIGNED",original.origin(),original.destination(),original.capturedAt(),now.minusSeconds(1),1500);when(snapshots.capture(null,7)).thenReturn(expired);assertThrows(ApiException.class,()->service.route(null,7));}
    @Test void locationUpdateRejected(){var s=snapshot(1,3,"ASSIGNED");var changed=new Snapshot(1,3,1,"ASSIGNED",new Coordinates(21.,85.),s.destination(),now,s.freshUntil(),1600);when(snapshots.capture(null,7)).thenReturn(s,changed);assertThrows(ApiException.class,()->service.route(null,7));}
    @Test void assignmentChangeWhileProviderBlockedRejected()throws Exception{
        var current=new AtomicReference<>(snapshot(1,3,"ASSIGNED"));var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(snapshots.capture(null,7)).thenAnswer(i->current.get());
        when(google.route(anyLong(),any(),any())).thenAnswer(i->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return new RoadRoute(2000,300,"encoded");});
        var executor=Executors.newSingleThreadExecutor();try{var result=executor.submit(()->service.route(null,7));assertTrue(entered.await(5,TimeUnit.SECONDS));current.set(snapshot(2,4,"ASSIGNED"));release.countDown();var error=assertThrows(ExecutionException.class,()->result.get(5,TimeUnit.SECONDS));assertInstanceOf(ApiException.class,error.getCause());assertEquals("ASSIGNMENT_CHANGED",((ApiException)error.getCause()).getCode());}finally{release.countDown();executor.shutdownNow();}
    }
}
