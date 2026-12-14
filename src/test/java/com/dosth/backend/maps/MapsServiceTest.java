package com.dosth.backend.maps;

import com.dosth.backend.service.*;
import com.dosth.backend.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class MapsServiceTest {
    @Test void authorizationPrecedesNetwork(){var participants=mock(MapsParticipantService.class);var google=mock(GoogleMapsClient.class);when(participants.require(null)).thenThrow(HelperWorkflowActor.denied());assertThrows(ApiException.class,()->new MapsService(participants,google).geocode(null,"Synthetic"));verifyNoInteractions(google);}
    @Test void callerTransactionRejected(){var participants=mock(MapsParticipantService.class);var google=mock(GoogleMapsClient.class);TransactionSynchronizationManager.setActualTransactionActive(true);try{assertThrows(ApiException.class,()->new MapsService(participants,google).geocode(null,"Synthetic"));verifyNoInteractions(participants,google);}finally{TransactionSynchronizationManager.clear();}}
    @Test void participantSnapshotCompletesBeforeProvider(){var participants=mock(MapsParticipantService.class);var google=mock(GoogleMapsClient.class);when(participants.require(null)).thenReturn(12L);new MapsService(participants,google).geocode(null,"Synthetic");var order=inOrder(participants,google);order.verify(participants).require(null);order.verify(google).geocode(12,"Synthetic");}
}
