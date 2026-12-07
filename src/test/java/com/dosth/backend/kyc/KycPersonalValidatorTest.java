package com.dosth.backend.kyc;

import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.KycDraftPatchRequest;
import com.dosth.backend.entity.KycApplication;
import com.dosth.backend.entity.KycApplicationStatus;
import com.dosth.backend.validation.KycPersonalValidator;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class KycPersonalValidatorTest {
    private final KycPersonalValidator validator=new KycPersonalValidator();

    @ParameterizedTest
    @ValueSource(strings={"123456","Ravi@1234","१२३४५६","١٢٣٤٥٦","１２３４５６","Ravi²","---"})
    void rejectsInvalidLegalNamesWithFieldErrors(String name){
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of("full_legal_name",name))))
            .isInstanceOfSatisfying(KycException.class,e->{
                assertThat(e.status().value()).isEqualTo(400);
                assertThat(e.errors()).containsOnlyKeys("full_legal_name");
                assertThat(e.getMessage()).doesNotContain(name);
            });
    }

    @ParameterizedTest
    @ValueSource(strings={"A. P. Rao","O'Connor","D’Arcy","Anne-Marie","Anne‐Marie","Anne‑Marie",
        "José Álvarez","Jose\u0301 Alvarez","अनन्या शर्मा","محمد علي","李 小龍","Jean·Luc","𐐀 Name","A"})
    void preservesUnicodeNamesAndExistingPunctuation(String name){
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,Map.of("full_legal_name",name))))
            .containsEntry("full_legal_name",name);
    }

    @ParameterizedTest
    @CsvSource({"city,123456","state,123456","city,१२३४५६","state,١٢٣٤٥٦","city,１２３４５６","state,123 456"})
    void rejectsNumericGeographicalNames(String field,String value){
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of(field,value))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys(field));
    }

    @ParameterizedTest
    @CsvSource({"city,São Paulo","city,L’Haÿ-les-Roses","city,Sector 62","city,6th of October",
        "city,ལྷ་ས་","state,Tamil Nadu","state,D.C.","state,Jammu & Kashmir","state,ओडिशा","state,Region 7"})
    void preservesFreeTextGeographicalNames(String field,String value){
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,Map.of(field,value)))).containsEntry(field,value);
    }

    @Test void preservesDraftOmissionNullClearingAndMaximumLengths(){
        var initial=application("A".repeat(150),"C".repeat(100),"S".repeat(100));
        var fields=new LinkedHashMap<String,String>();fields.put("city",null);
        var merged=validator.merge(initial,new KycDraftPatchRequest(0,fields));
        assertThat(merged).containsEntry("full_legal_name",initial.fullLegalName()).containsEntry("city",null)
            .containsEntry("state",initial.state());
        assertThat(validator.submissionErrors(initial)).isEmpty();
        assertThatThrownBy(()->validator.merge(initial,new KycDraftPatchRequest(0,Map.of(
            "full_legal_name","A".repeat(151),"city","C".repeat(101),"state","S".repeat(101)))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys("full_legal_name","city","state"));
    }

    @Test void revalidatesStoredInvalidDraftAtSubmissionWithoutRewritingIt(){
        var stored=application("Ravi@1234","123456","१२३४५६");
        assertThat(validator.submissionErrors(stored)).containsOnlyKeys("full_legal_name","city","state");
        assertThat(stored.fullLegalName()).isEqualTo("Ravi@1234");
        assertThat(validator.merge(stored,new KycDraftPatchRequest(0,Map.of("address_line2","Apartment 7"))))
            .containsEntry("full_legal_name","Ravi@1234");
    }

    @Test void preservesDatePinBlankControlAndRequiredFieldRules(){
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of(
            "full_legal_name"," ","city","Test\nCity","pin_code","012345","date_of_birth",LocalDate.now(java.time.ZoneOffset.UTC).toString()))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys("full_legal_name","city","pin_code","date_of_birth"));
        assertThat(validator.submissionErrors(null)).containsOnlyKeys("full_legal_name","date_of_birth","address_line1","city","state","pin_code");
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,Map.of("date_of_birth",LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1).toString(),"pin_code","111111"))))
            .containsEntry("pin_code","111111");
    }

    private KycApplication application(String name,String city,String state){
        return new KycApplication(1,name,LocalDate.of(1995,1,1),"Test Street",null,city,state,"560001",
            KycApplicationStatus.DRAFT,0,0,null,null,null,null,null,null,null);
    }
}
