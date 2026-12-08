package com.dosth.backend.helpermobile;

import java.time.*;
import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperDashboardReportingIntegrationTest extends HelperReadModelTestSupport {
    @Test void emptyApprovedAccountHasUsableDashboardAndExplicitTodayLedgerProvenance()throws Exception{
        mvc.perform(as(get("/api/v1/helpers/me/dashboard"),approvedHelper(),"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.availability.eligible").value(false))
            .andExpect(jsonPath("$.today_earnings.totalEarned").value(0))
            .andExpect(jsonPath("$.today_earnings.period").value("TODAY"))
            .andExpect(jsonPath("$.today_earnings.zone").value("UTC"))
            .andExpect(jsonPath("$.today_earnings.earningsSource").value("PAYMENT_LEDGER"))
            .andExpect(jsonPath("$.server_time").isString());
    }
    @Test void todayTotalsExcludePriorDaysAndOtherHelpersAndRetainActiveJobSummary()throws Exception{
        long id=approvedHelper(),other=approvedHelper();Instant today=LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
        earning(id,booking(id,"PAID"),today.plusSeconds(60),"INR","600","60","12","2.16");
        earning(id,booking(id,"PAID"),today.minusSeconds(1),"INR","900","90","0","0");
        earning(other,booking(other,"PAID"),today.plusSeconds(60),"INR","2000","200","0","0");
        long active=booking(id,"ASSIGNED");
        mvc.perform(as(get("/api/v1/helpers/me/dashboard"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.today_earnings.totalEarned").value(525.84))
            .andExpect(jsonPath("$.today_earnings.grossAmount").value(600))
            .andExpect(jsonPath("$.active_booking_count").value(1))
            .andExpect(jsonPath("$.active_bookings[0].booking_id").value(active));
    }
}
