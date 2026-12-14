package com.dosth.backend.service;

import com.dosth.backend.dto.MapsDtos.*;
import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class MapsService {
    private final MapsParticipantService participants; private final GoogleMapsClient google;
    public MapsService(MapsParticipantService participants,GoogleMapsClient google){this.participants=participants;this.google=google;}
    private long user(Authentication auth){outsideTransaction();return participants.require(auth);}
    public Predictions autocomplete(Authentication auth,String input){return google.autocomplete(user(auth),input);}
    public Place place(Authentication auth,String id){return google.place(user(auth),id);}
    public Places geocode(Authentication auth,String address){return google.geocode(user(auth),address);}
    public Places reverse(Authentication auth,Coordinates point){return google.reverse(user(auth),point);}
    public static void outsideTransaction(){
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new ApiException(HttpStatus.CONFLICT,"MAPS_TRANSACTION_NOT_ALLOWED","Maps requests require a completed caller transaction");
    }
}
