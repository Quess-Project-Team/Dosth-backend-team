package com.dosth.backend.kyc;
import com.dosth.backend.service.*;
import com.dosth.backend.dto.*;
import com.dosth.backend.common.exception.KycException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest
@Transactional
class KycDraftIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired KycApplicationService service;
    @Autowired ObjectMapper json;
    @Test void savesIncompleteDraftAndPreservesOmittedValues(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");var auth=KycFixtures.auth(id,"HELPER");
        service.save(auth,new KycDraftPatchRequest(0,Map.of("full_legal_name","Synthetic Legal Name")));
        var app=service.save(auth,new KycDraftPatchRequest(1,Map.of("city","Test City")));
        assertThat(app.personalInformation().get("full_legal_name")).isEqualTo("Synthetic Legal Name");
        assertThat(app.personalInformation().get("city")).isEqualTo("Test City");
        assertThat(app.phoneVerificationEstablished()).isFalse();
        assertThat(service.own(auth).version()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?",String.class,id)).isEqualTo("Synthetic Display Name");
    }
    @Test void rejectsInvalidPersonalInformationWithFieldErrors(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");
        assertThatThrownBy(()->service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(0,Map.of("pin_code","123","date_of_birth","2099-01-01"))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsKeys("pin_code","date_of_birth"));
        assertThatThrownBy(()->service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(0,Map.of("full_legal_name","123456"))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsEntry("full_legal_name","Full name must contain alphabets only."));
        for(String invalidName:List.of("Dilip123","Dilip Gopi 123","Dilip@Gopi")){
            assertThatThrownBy(()->service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(0,Map.of("full_legal_name",invalidName))))
                .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsEntry("full_legal_name","Full name must contain alphabets only."));
        }
        assertThatThrownBy(()->service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(0,Map.of("full_legal_name","   "))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsKey("full_legal_name"));
        var validSaved=service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(0,Map.of("full_legal_name","  Dilip   Gopi  Chand  ")));
        assertThat(validSaved.personalInformation().get("full_legal_name")).isEqualTo("Dilip Gopi Chand");
        var validTwoWords=service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(1,Map.of("full_legal_name","Dilip Gopi")));
        assertThat(validTwoWords.personalInformation().get("full_legal_name")).isEqualTo("Dilip Gopi");
        String underageDob=java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusYears(17).toString();
        assertThatThrownBy(()->service.save(KycFixtures.auth(id,"HELPER"),new KycDraftPatchRequest(2,Map.of("date_of_birth",underageDob))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsKey("date_of_birth"));
    }
    @Test void allowsExplicitNullButRejectsPhoneAndUnknownProperties()throws Exception{
        var request=json.readValue("{\"expected_version\":0,\"city\":null}",KycDraftPatchRequest.class);
        assertThat(request.fields()).containsEntry("city",null);
        assertThatThrownBy(()->json.readValue("{\"expected_version\":0,\"phone\":\"test\"}",KycDraftPatchRequest.class)).hasRootCauseInstanceOf(KycException.class);
    }
    @Test void validatesCategoriesAndPreservesSelection(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");var auth=KycFixtures.auth(id,"HELPER");
        long active=KycFixtures.category(jdbc,true),inactive=KycFixtures.category(jdbc,false);
        service.saveCategories(auth,new KycCategorySelectionRequest(0,List.of(active)));
        assertThat(service.categories(auth).selected()).extracting("id").containsExactly(active);
        assertThatThrownBy(()->service.saveCategories(auth,new KycCategorySelectionRequest(1,List.of(inactive)))).isInstanceOf(KycException.class);
        assertThatThrownBy(()->service.saveCategories(auth,new KycCategorySelectionRequest(1,List.of(Long.MAX_VALUE)))).isInstanceOf(KycException.class);
    }
    @Test void rejectsStaleVersionsSuspendedHelpersAndAdminImpersonation(){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");
        var auth=KycFixtures.auth(id,"HELPER");service.save(auth,new KycDraftPatchRequest(0,Map.of("city","Test")));
        assertThatThrownBy(()->service.save(auth,new KycDraftPatchRequest(0,Map.of("city","Other")))).isInstanceOf(KycException.class);
        assertThatThrownBy(()->service.own(KycFixtures.auth(id,"ADMIN"))).isInstanceOf(KycException.class);
        long suspended=KycFixtures.user(jdbc,"HELPER","SUSPENDED");
        assertThatThrownBy(()->service.own(KycFixtures.auth(suspended,"HELPER"))).isInstanceOf(KycException.class);
    }
}
