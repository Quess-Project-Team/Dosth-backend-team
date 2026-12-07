package com.dosth.backend.helpermobile;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Current DB state, rather than approval cached at token issuance, controls each operation. */
class HelperOperationalAuthorizationIntegrationTest extends HelperReadModelTestSupport {
    @Test void staleApprovedTokenIsDeniedOperationalReadsButRetainsProfileAndKycRecovery()throws Exception{
        long id=approvedHelper();String token=token(id,"HELPER");
        for(String approval:List.of("PENDING_APPROVAL","REJECTED")){
            jdbc.update("UPDATE helper_profiles SET approval_status=?::helper_approval_status WHERE user_id=?",approval,id);
            for(String path:List.of("/api/v1/helpers/me/dashboard","/api/v1/helpers/me/earnings","/api/v1/helpers/me/reviews"))
                mvc.perform(get(path).header("Authorization","Bearer "+token)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
            mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.approval_status").value(approval));
            mvc.perform(patch("/api/v1/helpers/me/profile").header("Authorization","Bearer "+token).contentType("application/json").content("{\"full_name\":\"Recovery Display Name\"}")).andExpect(status().isOk());
            mvc.perform(get("/api/v1/helpers/me/kyc").header("Authorization","Bearer "+token)).andExpect(status().isOk());
            mvc.perform(post("/api/v1/helpers/availability").header("Authorization","Bearer "+token).contentType("application/json").content("{\"online\":false}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OFFLINE"));
        }
        jdbc.update("UPDATE helper_profiles SET approval_status='APPROVED' WHERE user_id=?",id);
        for(String path:List.of("/api/v1/helpers/me/dashboard","/api/v1/helpers/me/earnings","/api/v1/helpers/me/reviews"))
            mvc.perform(get(path).header("Authorization","Bearer "+token)).andExpect(status().isOk());
    }
}
