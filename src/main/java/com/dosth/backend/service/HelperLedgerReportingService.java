package com.dosth.backend.service;

import com.dosth.backend.dto.HelperEarningsResponse;
import java.time.LocalDate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class HelperLedgerReportingService {
    private final HelperMobileActor actors;private final EarningsService ledger;
    public HelperLedgerReportingService(HelperMobileActor actors,EarningsService ledger){this.actors=actors;this.ledger=ledger;}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public HelperEarningsResponse read(Authentication auth,int page,int size,LocalDate from,LocalDate to,String period,String zone){
        return ledger.getHelperEarnings(actors.requireOperationalHelper(auth,false),page,size,from,to,period,zone);
    }
}
