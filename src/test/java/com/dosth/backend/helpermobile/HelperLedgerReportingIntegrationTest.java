package com.dosth.backend.helpermobile;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperLedgerReportingIntegrationTest extends HelperReadModelTestSupport {
    @Test void canonicalLedgerRetainsFieldsAndAddsOwnedGrossDeductionsCurrencyAndDates()throws Exception{
        long id=approvedHelper(),other=approvedHelper(),first=booking(id,"PAID"),second=booking(id,"PAID");
        earning(id,first,Instant.parse("2026-11-18T09:00:00Z"),"INR","600","60","12","2.16");
        earning(id,second,Instant.parse("2026-11-18T10:00:00Z"),"INR","300","30","0","0");
        earning(id,booking(id,"PAID"),Instant.parse("2026-11-19T00:00:00Z"),"INR","900","90","0","0");
        earning(other,booking(other,"PAID"),Instant.parse("2026-11-18T11:00:00Z"),"INR","1000","100","0","0");
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("from","2026-11-18").param("to","2026-11-18").param("size","1"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalEarned").value(795.84)).andExpect(jsonPath("$.totalJobs").value(2))
            .andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.totalPages").value(2)).andExpect(jsonPath("$.entries[0].bookingId").value(second))
            .andExpect(jsonPath("$.grossAmount").value(900)).andExpect(jsonPath("$.commissionAmount").value(90))
            .andExpect(jsonPath("$.gatewayFeeAmount").value(12)).andExpect(jsonPath("$.gatewayTaxAmount").value(2.16))
            .andExpect(jsonPath("$.totalDeductions").value(104.16)).andExpect(jsonPath("$.currency").value("INR"))
            .andExpect(jsonPath("$.payoutStatus").value("NOT_TRACKED")).andExpect(jsonPath("$.earningsSource").value("PAYMENT_LEDGER"))
            .andExpect(jsonPath("$.dateBasis").value("LEDGER_CREATED_AT")).andExpect(jsonPath("$.serverTime").isString());
    }
    @Test void timezoneCalendarBoundsIncludeLastInstantAndExcludeFollowingMidnight()throws Exception{
        long id=approvedHelper();
        for(String time:new String[]{"2026-11-17T18:29:59Z","2026-11-17T18:30:00Z","2026-11-18T18:29:59Z","2026-11-18T18:30:00Z"})
            earning(id,booking(id,"PAID"),Instant.parse(time),"INR","100","10","0","0");
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("from","2026-11-18").param("to","2026-11-18").param("zone","Asia/Kolkata"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalEarned").value(180)).andExpect(jsonPath("$.totalJobs").value(2))
            .andExpect(jsonPath("$.zone").value("Asia/Kolkata"));
    }
    @Test void adjustmentsRemainSeparateAndMixedCurrenciesFailClosed()throws Exception{
        long id=approvedHelper(),b=booking(id,"PAID");long row=earning(id,b,Instant.now(),"INR","600","60","0","0");
        jdbc.update("INSERT INTO ledger_entries(payment_id,booking_id,entry_type,beneficiary,user_id,amount,created_at) SELECT payment_id,booking_id,'ADJUSTMENT','HELPER',user_id,10,created_at+interval '1 second' FROM ledger_entries WHERE id=?",row);
        mvc.perform(as(get("/api/v1/helpers/me/earnings"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalEarned").value(550)).andExpect(jsonPath("$.adjustmentAmount").value(10))
            .andExpect(jsonPath("$.grossAmount").value(600)).andExpect(jsonPath("$.entries[0].grossAmount").isEmpty());
        earning(id,booking(id,"PAID"),Instant.now(),"USD","100","10","0","0");
        mvc.perform(as(get("/api/v1/helpers/me/earnings"),id,"HELPER"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EARNINGS_CURRENCY_MISMATCH"));
    }
    @Test void equalTimestampPaginationHasStableTiesAndLargePagesDoNotOverflow()throws Exception{
        long id=approvedHelper(),first=booking(id,"PAID"),second=booking(id,"PAID");Instant now=Instant.now();
        earning(id,first,now,"INR","100","10","0","0");earning(id,second,now,"INR","100","10","0","0");
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("size","1"),id,"HELPER")).andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].bookingId").value(second));
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("size","1").param("page","1"),id,"HELPER")).andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].bookingId").value(first));
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("page",Integer.toString(Integer.MAX_VALUE)).param("size","100"),id,"HELPER")).andExpect(status().isOk()).andExpect(jsonPath("$.entries").isEmpty());
    }
    @Test void invalidDatesTimezoneAndMixedPeriodArgumentsAreRejected()throws Exception{
        long id=approvedHelper();
        for(String[] p:new String[][]{{"from","invalid"},{"zone","Not/A_Zone"},{"period","unsupported"}})
            mvc.perform(as(get("/api/v1/helpers/me/earnings").param(p[0],p[1]),id,"HELPER")).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("from","2026-11-19").param("to","2026-11-18"),id,"HELPER")).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/v1/helpers/me/earnings").param("period","TODAY").param("from","2026-11-18"),id,"HELPER")).andExpect(status().isBadRequest());
    }
}
