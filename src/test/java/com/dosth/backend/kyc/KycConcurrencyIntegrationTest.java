package com.dosth.backend.kyc;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.service.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
class KycConcurrencyIntegrationTest {
    @Autowired JdbcTemplate jdbc;@Autowired KycApplicationService apps;@Autowired KycDocumentService docs;
    @Autowired KycSubmissionService submissions;@Autowired KycReviewService reviews;
    @Test void exactlyOneConcurrentAdminDecisionCommits()throws Exception{
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE"),admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        var helper=KycFixtures.auth(id,"HELPER");var reviewer=KycFixtures.auth(admin,"ADMIN");
        apps.save(helper,new KycDraftPatchRequest(0,Map.of("full_legal_name","Synthetic Person","date_of_birth","1995-01-01",
            "address_line1","Test Street","city","Test City","state","Test State","pin_code","560001")));
        apps.saveCategories(helper,new KycCategorySelectionRequest(1,List.of(KycFixtures.category(jdbc,true))));
        for(var type:KycDocumentType.values())docs.upload(helper,type,apps.own(helper).version(),LocalKycDocumentStorageTest.image());
        var submitted=submissions.submit(helper,apps.own(helper).version());
        var app=reviews.start(reviewer,id,new KycReviewRequest(submitted.version(),1));
        var request=KycWorkflowIntegrationTest.decision(app,"APPROVED",null);
        var barrier=new CyclicBarrier(2);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            Callable<Integer> task=()->{barrier.await(10,TimeUnit.SECONDS);try{reviews.decide(reviewer,id,request);return 200;}catch(KycException e){return e.status().value();}};
            var a=executor.submit(task);var b=executor.submit(task);
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kyc_review_events WHERE helper_id=? AND event_type='APPROVED'",Long.class,id)).isEqualTo(1);
    }
    @Test void exactlyOneConcurrentUploadUsesTheExpectedVersion()throws Exception{
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");var auth=KycFixtures.auth(id,"HELPER");var barrier=new CyclicBarrier(2);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            Callable<Integer> task=()->{barrier.await(10,TimeUnit.SECONDS);try{docs.upload(auth,KycDocumentType.ADDRESS_PROOF,0,LocalKycDocumentStorageTest.image());return 200;}catch(KycException e){return e.status().value();}};
            var a=executor.submit(task);var b=executor.submit(task);
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(apps.own(auth).documents()).hasSize(1);
        assertThat(apps.own(auth).version()).isEqualTo(1);
    }
}
