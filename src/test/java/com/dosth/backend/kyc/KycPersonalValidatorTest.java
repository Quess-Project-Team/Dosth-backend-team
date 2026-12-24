package com.dosth.backend.kyc;

import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.KycDraftPatchRequest;
import com.dosth.backend.entity.KycApplication;
import com.dosth.backend.entity.KycApplicationStatus;
import com.dosth.backend.validation.KycPersonalValidator;
import java.time.*;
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
    @ValueSource(strings={"123456","Ravi@1234","१२३४५६","١٢٣٤٥٦","１２３４５６","Ravi²","---","A",
        "A@B","A/B","'Anne","\u0301Anne","Ravi😀"})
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
        "José Álvarez","Jose\u0301 Alvarez","अनन्या शर्मा","محمد علي","李 小龍","Jean·Luc","𐐀 Name","A."})
    void preservesUnicodeNamesAndExistingPunctuation(String name){
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,Map.of("full_legal_name",name))))
            .containsEntry("full_legal_name",name);
    }

    @ParameterizedTest
    @ValueSource(strings={"123456","Dilip123","Dilip Gopi 123","Dilip@Gopi"})
    void preservesPr25FieldErrorsForDraftAndFinalSubmission(String name){
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of("full_legal_name",name))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors())
                .containsOnlyKeys("full_legal_name").containsEntry("full_legal_name","Full name must contain alphabets only."));
        assertThat(validator.submissionErrors(application(name,"Test City","Test State")))
            .containsOnlyKeys("full_legal_name").containsEntry("full_legal_name","Full name must contain alphabets only.");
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
            .isInstanceOfSatisfying(KycException.class,e->{
                assertThat(e.errors()).containsOnlyKeys("full_legal_name","city","pin_code","date_of_birth");
                assertThat(e.errors().get("pin_code")).isEqualTo("A six-digit Indian PIN is required");
            });
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of("pin_code","12345"))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors())
                .containsOnlyKeys("pin_code").containsEntry("pin_code","A six-digit Indian PIN is required"));
        for(String invalidPin:java.util.List.of("111111","123456","912345")){
            assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of("pin_code",invalidPin))))
                .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors())
                    .containsOnlyKeys("pin_code").containsEntry("pin_code","Enter a valid Indian PIN code"));
        }
        assertThat(validator.submissionErrors(null)).containsOnlyKeys("full_legal_name","date_of_birth","address_line1","city","state","pin_code");
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,Map.of("date_of_birth",LocalDate.now(ZoneOffset.UTC).minusYears(18).toString(),"pin_code","560001"))))
            .containsEntry("pin_code","560001");
    }

    @Test void normalizesNameWhitespaceWithoutChangingUnicodeSpellingOrOtherFields(){
        var fields=Map.of("full_legal_name","  Jose\u0301\u00a0  D’Arcy  ","city","Sector 62");
        assertThat(validator.merge(null,new KycDraftPatchRequest(0,fields)))
            .containsEntry("full_legal_name","Jose\u0301 D’Arcy").containsEntry("city","Sector 62");
        assertThatThrownBy(()->validator.merge(null,new KycDraftPatchRequest(0,Map.of("full_legal_name","A\tB"))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys("full_legal_name"));
    }

    @ParameterizedTest
    @CsvSource({"2026-12-07,2008-12-07,true","2026-12-07,2008-12-06,true","2026-12-07,2008-12-08,false",
        "2026-12-07,2009-12-07,false","2026-02-28,2008-02-28,true","2026-02-28,2008-02-29,false",
        "2026-03-01,2008-02-29,true","2028-02-29,2010-02-28,true","2028-02-29,2010-03-01,false"})
    void enforcesTheSameUtcAgeBoundaryForDraftAndStoredSubmission(String today,String dob,boolean accepted){
        var fixed=new KycPersonalValidator(Clock.fixed(Instant.parse(today+"T12:00:00Z"),ZoneOffset.UTC));
        var patch=new KycDraftPatchRequest(0,Map.of("date_of_birth",dob));
        var stored=application("Synthetic Name","Test City","Test State",LocalDate.parse(dob));
        if(accepted){
            assertThat(fixed.merge(null,patch)).containsEntry("date_of_birth",LocalDate.parse(dob));
            assertThat(fixed.submissionErrors(stored)).isEmpty();
        }else{
            assertThatThrownBy(()->fixed.merge(null,patch)).isInstanceOfSatisfying(KycException.class,e->{
                assertThat(e.errors()).containsOnlyKeys("date_of_birth");
                assertThat(e.errors().get("date_of_birth")).isEqualTo("Helper must be at least 18 years old");
            });
            assertThat(fixed.submissionErrors(stored)).containsOnlyKeys("date_of_birth");
        }
    }

    @ParameterizedTest @ValueSource(strings={"2026-12-07","2026-12-08","2025-02-29","2008-13-01","not-a-date"})
    void retainsInvalidAndNonPastDateRejection(String dob){
        var fixed=new KycPersonalValidator(Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"),ZoneOffset.UTC));
        assertThatThrownBy(()->fixed.merge(null,new KycDraftPatchRequest(0,Map.of("date_of_birth",dob))))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys("date_of_birth"));
    }

    private KycApplication application(String name,String city,String state){
        return application(name,city,state,LocalDate.of(1995,1,1));
    }
    private KycApplication application(String name,String city,String state,LocalDate dob){
        return new KycApplication(1,name,dob,"Test Street",null,city,state,"560001",
            KycApplicationStatus.DRAFT,false,0,0,null,null,null,null,null,null,null);
    }
}
