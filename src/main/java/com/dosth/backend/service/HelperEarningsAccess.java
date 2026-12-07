package com.dosth.backend.service;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Keeps current-account authorization when the public earnings handler switches to PR #10. */
@Service
public class HelperEarningsAccess {
    private final HelperMobileActor actors;
    public HelperEarningsAccess(HelperMobileActor actors){this.actors=actors;}
    @Transactional public boolean allowed(Authentication authentication){
        try{actors.requireOperationalHelper(authentication,false);return true;}
        catch(RuntimeException unavailableOrDenied){return false;}
    }
}
