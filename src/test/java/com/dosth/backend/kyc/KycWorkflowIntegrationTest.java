package com.dosth.backend.kyc;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.service.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
@Transactional
class KycWorkflowIntegrationTest {
    @Autowired JdbcTemplate jdbc;@Autowired KycApplicationService apps;@Autowired KycDocumentService docs;
    @Autowired KycSubmissionService submissions;@Autowired KycReviewService reviews;
    @Autowired HelperEligibilityService eligibility;@Autowired KycReviewRepository history;
    record Fixture(long id,org.springframework.security.core.Authentication helper,org.springframework.security.core.Authentication admin){}
    Fixture prepared(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE"),admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        var auth=KycFixtures.auth(id,"HELPER");
        apps.save(auth,new KycDraftPatchRequest(0,Map.of("full_legal_name","Synthetic Legal Name","date_of_birth","1995-01-01",
            "address_line1","Synthetic Street","city","Test City","state","Test State","pin_code","560001")));
        apps.saveCategories(auth,new KycCategorySelectionRequest(1,List.of(KycFixtures.category(jdbc,true))));
        for(var type:KycDocumentType.values())docs.upload(auth,type,apps.own(auth).version(),LocalKycDocumentStorageTest.image());
        return new Fixture(id,auth,KycFixtures.auth(admin,"ADMIN"));
    }
    @Test void completesSubmissionReviewApprovalAndEligibility(){
        var f=prepared();var submitted=submissions.submit(f.helper,apps.own(f.helper).version());
        assertThat(submitted.status()).isEqualTo(KycApplicationStatus.SUBMITTED);
        assertThat(eligibility.check(f.id).eligible()).isFalse();
        var reviewing=reviews.start(f.admin,f.id,new KycReviewRequest(submitted.version(),1));
        var approved=reviews.decide(f.admin,f.id,decision(reviewing,"APPROVED",null));
        assertThat(approved.status()).isEqualTo(KycApplicationStatus.APPROVED);
        assertThat(eligibility.check(f.id).eligible()).isTrue();
        assertThat(history.snapshots(f.id)).hasSize(1);
        assertThat(reviews.history(f.admin,f.id).events()).hasSize(3);
        assertThatThrownBy(()->docs.delete(f.helper,approved.documents().getFirst().documentId(),approved.version())).isInstanceOf(KycException.class);
    }
    @Test void rejectsThenReplacesOnlyRejectedDocumentAndResubmits()throws Exception{
        var f=prepared();var s=submissions.submit(f.helper,apps.own(f.helper).version());
        var r=reviews.start(f.admin,f.id,new KycReviewRequest(s.version(),1));
        long rejected=r.documents().getFirst().documentId();
        var rejectedApp=reviews.decide(f.admin,f.id,decision(r,"REJECTED",rejected));
        assertThat(rejectedApp.reviewerRemarks()).isEqualTo("Synthetic correction required");
        assertThatThrownBy(()->submissions.submit(f.helper,rejectedApp.version())).isInstanceOf(KycException.class);
        var replacement=docs.upload(f.helper,rejectedApp.documents().getFirst().documentType(),rejectedApp.version(),LocalKycDocumentStorageTest.image());
        var second=submissions.submit(f.helper,replacement.applicationVersion());
        assertThat(second.submissionNumber()).isEqualTo(2);
        assertThat(second.documents().stream().filter(d->d.status()==KycDocumentStatus.APPROVED)).hasSize(3);
        var secondReview=reviews.start(f.admin,f.id,new KycReviewRequest(second.version(),2));
        reviews.decide(f.admin,f.id,decision(secondReview,"APPROVED",null));
        assertThat(eligibility.check(f.id).eligible()).isTrue();
        assertThat(history.snapshots(f.id)).hasSize(2);
        assertThat(reviews.history(f.admin,f.id).events()).extracting(e->e.get("event_type")).contains("REJECTED","RESUBMITTED","APPROVED");
        try(var old=docs.adminContent(f.admin,f.id,rejected).input()){assertThat(old.readAllBytes()).isNotEmpty();}
    }
    @Test void requiresCorrectionOfRejectedPersonalField(){
        var f=prepared();var s=submissions.submit(f.helper,apps.own(f.helper).version());
        var r=reviews.start(f.admin,f.id,new KycReviewRequest(s.version(),1));
        var request=new KycDecisionRequest(r.version(),1,"REJECTED","Correct city",decision(r,"APPROVED",null).documentDecisions(),List.of("city"));
        var rejected=reviews.decide(f.admin,f.id,request);
        assertThatThrownBy(()->submissions.submit(f.helper,rejected.version())).isInstanceOf(KycException.class);
        var corrected=apps.save(f.helper,new KycDraftPatchRequest(rejected.version(),Map.of("city","Corrected City")));
        assertThat(submissions.submit(f.helper,corrected.version()).submissionNumber()).isEqualTo(2);
    }
    @Test void rejectsIncompleteDuplicateAndStaleSubmission(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");var auth=KycFixtures.auth(id,"HELPER");
        assertThatThrownBy(()->submissions.submit(auth,0)).isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsKeys("full_legal_name","documents.GOVERNMENT_ID_FRONT","category_ids"));
        var f=prepared();long version=apps.own(f.helper).version();submissions.submit(f.helper,version);
        assertThatThrownBy(()->submissions.submit(f.helper,version)).isInstanceOf(KycException.class);
        assertThatThrownBy(()->docs.upload(f.helper,KycDocumentType.ADDRESS_PROOF,version,LocalKycDocumentStorageTest.image())).isInstanceOf(KycException.class);
    }
    @Test void rejectsPreviouslyStoredInvalidPersonalFieldsBeforeSubmissionSideEffects(){
        var f=prepared();long version=apps.own(f.helper).version();
        // Reproduce a draft saved before semantic validation existed, only in this rolled-back fixture.
        jdbc.update("UPDATE helper_kyc_applications SET full_legal_name='Ravi@1234',city='123456',state='123456' WHERE helper_id=?",f.id);
        assertThatThrownBy(()->submissions.submit(f.helper,version)).isInstanceOfSatisfying(KycException.class,e->{
            assertThat(e.status().value()).isEqualTo(400);
            assertThat(e.errors()).containsOnlyKeys("full_legal_name","city","state");
        });
        var unchanged=apps.own(f.helper);
        assertThat(unchanged.status()).isEqualTo(KycApplicationStatus.DRAFT);
        assertThat(unchanged.version()).isEqualTo(version);
        assertThat(unchanged.submissionNumber()).isZero();
        assertThat(unchanged.personalInformation().get("full_legal_name")).isEqualTo("Ravi@1234");
        assertThat(history.snapshots(f.id)).isEmpty();
        assertThat(history.history(f.id)).isEmpty();
    }
    @Test void storedUnderageDraftCannotSubmitOrCreateHistory(){
        var f=prepared();long version=apps.own(f.helper).version();
        String dob=java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusYears(17).toString();
        jdbc.update("UPDATE helper_kyc_applications SET date_of_birth=?::date WHERE helper_id=?",dob,f.id);
        assertThatThrownBy(()->submissions.submit(f.helper,version)).isInstanceOfSatisfying(KycException.class,e->{
            assertThat(e.errors()).containsOnlyKeys("date_of_birth");
            assertThat(e.errors().get("date_of_birth")).isEqualTo("Helper must be at least 18 years old");
        });
        var unchanged=apps.own(f.helper);
        assertThat(unchanged.status()).isEqualTo(KycApplicationStatus.DRAFT);
        assertThat(unchanged.version()).isEqualTo(version);
        assertThat(unchanged.submissionNumber()).isZero();
        assertThat(unchanged.personalInformation().get("date_of_birth").toString()).isEqualTo(dob);
        assertThat(history.snapshots(f.id)).isEmpty();
        assertThat(history.history(f.id)).isEmpty();
    }
    @Test void rejectsCrossHelperContentAndInactiveReviewers(){
        var f=prepared();long doc=apps.own(f.helper).documents().getFirst().documentId();
        long another=KycFixtures.user(jdbc,"HELPER","ACTIVE");
        assertThatThrownBy(()->docs.ownContent(KycFixtures.auth(another,"HELPER"),doc)).isInstanceOfSatisfying(KycException.class,e->assertThat(e.status().value()).isEqualTo(404));
        long suspended=KycFixtures.user(jdbc,"ADMIN","SUSPENDED");
        assertThatThrownBy(()->reviews.detail(KycFixtures.auth(suspended,"ADMIN"),f.id)).isInstanceOf(KycException.class);
        assertThatThrownBy(()->docs.adminContent(f.admin,f.id,doc)).isInstanceOf(KycException.class);
    }
    @Test void deletionCreatesTombstoneAndDoesNotPermitSubmission(){
        var f=prepared();var app=apps.own(f.helper);long doc=app.documents().getFirst().documentId();
        docs.delete(f.helper,doc,app.version());
        assertThat(apps.own(f.helper).documents()).hasSize(3);
        assertThatThrownBy(()->docs.ownContent(f.helper,doc)).isInstanceOf(KycException.class);
        assertThatThrownBy(()->submissions.submit(f.helper,apps.own(f.helper).version())).isInstanceOf(KycException.class);
    }
    @Test void approvalPreservesIndependentAccountAndHelperSuspension(){
        var f=prepared();var s=submissions.submit(f.helper,apps.own(f.helper).version());
        var r=reviews.start(f.admin,f.id,new KycReviewRequest(s.version(),1));
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",f.id);
        jdbc.update("UPDATE helper_profiles SET approval_status='SUSPENDED' WHERE user_id=?",f.id);
        reviews.decide(f.admin,f.id,decision(r,"APPROVED",null));
        assertThat(eligibility.check(f.id).reasons()).contains("ACCOUNT_INACTIVE","HELPER_NOT_APPROVED");
        assertThat(jdbc.queryForObject("SELECT status::text FROM users WHERE id=?",String.class,f.id)).isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("SELECT approval_status::text FROM helper_profiles WHERE user_id=?",String.class,f.id)).isEqualTo("SUSPENDED");
    }
    static KycDecisionRequest decision(KycApplicationResponse app,String decision,Long rejected){
        return new KycDecisionRequest(app.version(),app.submissionNumber(),decision,
            "REJECTED".equals(decision)?"Synthetic correction required":null,
            app.documents().stream().map(d->new KycDecisionRequest.DocumentDecision(d.documentId(),
                Objects.equals(d.documentId(),rejected)?KycDocumentStatus.REJECTED:KycDocumentStatus.APPROVED,
                Objects.equals(d.documentId(),rejected)?"Synthetic image unclear":null)).toList(),List.of());
    }
}
