package com.dosth.backend.helpermobile;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperAccountSummaryIntegrationTest extends HelperReadModelTestSupport {
    @Test void profileReturnsCurrentAccountAndKycStatesAndOnlyPermittedUpdates()throws Exception{
        long id=helper();
        mvc.perform(as(get("/api/v1/helpers/me/profile"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.account_status").value("ACTIVE"))
            .andExpect(jsonPath("$.approval_status").value("PENDING_APPROVAL")).andExpect(jsonPath("$.kyc_status").value("DRAFT"));
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{\"full_name\":\"New Display Name\"}"),id,"HELPER"))
            .andExpect(status().isBadRequest());
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{\"nickname\":\"Shiva\"}"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value("Shiva")).andExpect(jsonPath("$.account_status").value("ACTIVE"));
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{\"account_status\":\"ACTIVE\"}"),id,"HELPER")).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?",String.class,id)).isEqualTo("Synthetic Read Model Helper");
    }
    @Test void restrictedAccountsReceiveTruthfulStatesAndCannotMutateProfile()throws Exception{
        long id=helper();
        for(String state:new String[]{"SUSPENDED","DEACTIVATED"}){
            jdbc.update("UPDATE users SET status=?::user_status WHERE id=?",state,id);
            mvc.perform(as(get("/api/v1/helpers/me/dashboard"),id,"HELPER"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_ACCOUNT_"+state))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("account_status")).andExpect(jsonPath("$.fieldErrors[0].message").value(state));
            mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{\"nickname\":\"Forbidden\"}"),id,"HELPER")).andExpect(status().isForbidden());
        }
        assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?",String.class,id)).isEqualTo("Synthetic Read Model Helper");
    }
}
