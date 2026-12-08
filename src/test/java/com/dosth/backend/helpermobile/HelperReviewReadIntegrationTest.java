package com.dosth.backend.helpermobile;

import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HelperReviewReadIntegrationTest extends HelperReadModelTestSupport {
    private long review(long helper,String status,boolean hidden,boolean ended){
        long b=booking(helper,status);
        if(ended)jdbc.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '1 hour',now())",b);
        return jdbc.queryForObject("INSERT INTO ratings(booking_id,from_user_id,to_user_id,score,comment,is_hidden) SELECT id,customer_id,helper_id,5,'Synthetic feedback',? FROM bookings WHERE id=? RETURNING id",Long.class,hidden,b);
    }
    @Test void onlyVisibleCompletedOwnedFeedbackIsReturnedWithoutCustomerIdentity()throws Exception{
        long id=approvedHelper();long visible=review(id,"PAID",false,true);review(id,"COMPLETED",true,true);
        review(id,"STARTED",false,false);review(approvedHelper(),"PAID",false,true);
        mvc.perform(as(get("/api/v1/helpers/me/reviews"),id,"HELPER"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.content[0].id").value(visible))
            .andExpect(jsonPath("$.content[0].comment").value("Synthetic feedback"))
            .andExpect(jsonPath("$.content[0].from_user_id").doesNotExist()).andExpect(jsonPath("$.content[0].customer_id").doesNotExist());
    }
    @Test void stablePagingAndRoleAccountValidationProtectReviewHistory()throws Exception{
        long id=approvedHelper();review(id,"COMPLETED",false,true);long latest=review(id,"DISPUTED",false,true);
        mvc.perform(as(get("/api/v1/helpers/me/reviews").param("size","1"),id,"HELPER")).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.content[0].id").value(latest));
        mvc.perform(as(get("/api/v1/helpers/me/reviews").param("page","-1"),id,"HELPER")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/helpers/me/reviews")).andExpect(status().isUnauthorized());
        mvc.perform(as(get("/api/v1/helpers/me/reviews"),user("CUSTOMER"),"CUSTOMER")).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET status='DEACTIVATED' WHERE id=?",id);
        mvc.perform(as(get("/api/v1/helpers/me/reviews"),id,"HELPER")).andExpect(status().isForbidden());
    }
}
