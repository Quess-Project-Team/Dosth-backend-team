package com.dosth.backend.helpermobile;

import com.dosth.backend.service.BillService;
import com.dosth.backend.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperBillingCompatibilityIntegrationTest extends HelperReadModelTestSupport {
    @Autowired BillService bills;
    @Test void earlyBillReadsAreExplicitPreviewsAndDoNotPersistEstimatedFinalBills()throws Exception{
        long h=approvedHelper(),b=booking(h,"ASSIGNED");
        mvc.perform(as(get("/api/v1/bookings/"+b+"/bill"),h,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.billingState").value("PREVIEW_NOT_POSTED"))
            .andExpect(jsonPath("$.durationBasis").value("ESTIMATED_PREVIEW")).andExpect(jsonPath("$.totalAmount").value(600));
        assertThat(bills.findBillByBookingId(b)).isEmpty();
        assertThatThrownBy(()->bills.getOrCreateBill(b)).isInstanceOf(ApiException.class);
    }
    @Test void finalizationUsesActualTimeAndReconcilesOnlyUnpaidLegacyEstimates(){
        long h=approvedHelper(),b=booking(h,"COMPLETED");var estimate=bills.getOrCreateBill(b);
        jdbc.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '30 minutes',now())",b);
        var actual=bills.finalizeTrackedBill(b);
        assertThat(actual.id()).isEqualTo(estimate.id());assertThat(actual.actualMinutes()).isEqualTo(30);
        assertThat(actual.totalAmount()).isEqualByComparingTo("300");assertThat(bills.durationBasis(actual)).isEqualTo("SERVER_JOB_SESSION");
        assertThat(bills.finalizeTrackedBill(b).actualMinutes()).isEqualTo(30);
    }
    @Test void existingPaymentPreventsAnyBillRewrite(){
        long h=approvedHelper(),b=booking(h,"COMPLETED");var original=bills.getOrCreateBill(b);
        jdbc.update("INSERT INTO payments(booking_id,gateway,amount,status) VALUES (?,'MOCK',?,'CREATED')",b,original.totalAmount());
        jdbc.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '30 minutes',now())",b);
        assertThatThrownBy(()->bills.finalizeTrackedBill(b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("BILL_RECONCILIATION_REQUIRED"));
        assertThat(bills.findBillByBookingId(b).orElseThrow().totalAmount()).isEqualByComparingTo(original.totalAmount());
    }
}
