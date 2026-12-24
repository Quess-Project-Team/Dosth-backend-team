package com.dosth.backend.kyc;

import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.config.KycProfilePhotoProperties;
import com.dosth.backend.dto.KycApplicationResponse;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.service.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycPersonalValidator;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises the real submission/validation boundary without a Spring context or external services. */
class KycSubmissionValidationTest {
    private static final long HELPER=17;
    private final KycActorService actors=mock(KycActorService.class);
    private final KycApplicationRepository applications=mock(KycApplicationRepository.class);
    private final KycDocumentRepository documents=mock(KycDocumentRepository.class);
    private final HelperCategoryRepository categories=mock(HelperCategoryRepository.class);
    private final KycReviewRepository reviews=mock(KycReviewRepository.class);
    private final LocalKycDocumentStorage storage=mock(LocalKycDocumentStorage.class);
    private final KycApplicationService responses=mock(KycApplicationService.class);
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final Authentication authentication=mock(Authentication.class);
    private final KycPersonalValidator validator=new KycPersonalValidator();
    private final KycProfilePhotoProperties profilePhotoProperties=new KycProfilePhotoProperties();
    private final KycActorService.Helper helper=new KycActorService.Helper(HELPER,"synthetic","ACTIVE","PENDING_APPROVAL");
    private final List<HelperCategoryRepository.Category> selected=List.of(new HelperCategoryRepository.Category(5,"Synthetic",true));
    private final KycSubmissionService service=new KycSubmissionService(actors,applications,documents,categories,reviews,storage,validator,responses,jdbc,profilePhotoProperties);

    @BeforeEach void otherwiseCompleteSubmission(){
        when(actors.helper(authentication,true)).thenReturn(helper);
        when(categories.selected(HELPER)).thenReturn(selected);
        when(categories.lockActive(5)).thenReturn(true);
        when(documents.current(HELPER)).thenReturn(Arrays.stream(KycDocumentType.values()).map(type->
            new KycDocument(type.ordinal()+1,HELPER,type,"synthetic-key-"+type,"synthetic.png","image/png",12,
                "synthetic-checksum",1,true,KycDocumentStatus.PENDING_APPROVAL,null,null,null,null,null,null)).toList());
        when(storage.usable(anyString(),anyLong(),anyString())).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({"full_legal_name,123456","full_legal_name,Ravi@1234","city,123456","state,१२३४५६"})
    void storedInvalidFieldPreventsSubmissionWrites(String field,String invalid){
        var app=application(Map.of(field,invalid));
        when(applications.lockOrCreate(HELPER)).thenReturn(app);

        assertThatThrownBy(()->service.submit(authentication,3))
            .isInstanceOfSatisfying(KycException.class,e->{
                assertThat(e.status().value()).isEqualTo(400);
                assertThat(e.errors()).containsOnlyKeys(field);
            });

        verifyNoSubmissionSideEffects();
        assertThat(validator.personal(app)).containsEntry(field,invalid);
        assertThat(app.version()).isEqualTo(3);
        assertThat(app.status()).isEqualTo(KycApplicationStatus.DRAFT);
    }

    @Test void aggregatesAllStoredSemanticFailuresWithoutSubmittingOrRewritingThem(){
        var app=application(Map.of("full_legal_name","Ravi@1234","city","123456","state","123456"));
        when(applications.lockOrCreate(HELPER)).thenReturn(app);

        assertThatThrownBy(()->service.submit(authentication,3))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsOnlyKeys("full_legal_name","city","state"));

        verifyNoSubmissionSideEffects();
        assertThat(app.fullLegalName()).isEqualTo("Ravi@1234");
        assertThat(app.city()).isEqualTo("123456");
        assertThat(app.state()).isEqualTo("123456");
    }

    @Test void validUnicodeAndGeographicalDigitsReachSubmissionWithoutRewritingPersonalInformation(){
        var app=application(Map.of("full_legal_name","Jose\u0301 D’Arcy","city","Sector 62","state","ओडिशा",
            "date_of_birth",LocalDate.now(java.time.ZoneOffset.UTC).minusYears(18).toString()));
        when(applications.lockOrCreate(HELPER)).thenReturn(app);
        when(applications.find(HELPER)).thenReturn(Optional.of(app));
        var expected=new KycApplicationResponse(HELPER,"synthetic",false,validator.personal(app),KycApplicationStatus.SUBMITTED,
            4,1,null,null,null,null,selected,List.of(),List.of());
        when(responses.response(helper,app)).thenReturn(expected);

        assertThat(service.submit(authentication,3)).isSameAs(expected);

        verify(applications).submit(HELPER);
        verify(applications).touch(HELPER);
        verify(applications,never()).savePersonal(anyLong(),anyMap());
        verify(reviews).snapshot(eq(HELPER),eq(1),eq(validator.personal(app)),eq(selected),anyList());
        verify(reviews).event(HELPER,1,HELPER,"SUBMITTED","DRAFT","SUBMITTED",null,List.of(),List.of());
        verify(jdbc).update(contains("UPDATE helper_profiles SET approval_status='PENDING_APPROVAL'"),eq(HELPER));
        assertThat(app.fullLegalName()).isEqualTo("Jose\u0301 D’Arcy");
        assertThat(app.city()).isEqualTo("Sector 62");
        assertThat(app.state()).isEqualTo("ओडिशा");
    }

    @Test void previouslyStoredUnderageDraftCannotBypassSubmissionValidation(){
        String dob=LocalDate.now(java.time.ZoneOffset.UTC).minusYears(17).toString();
        var app=application(Map.of("date_of_birth",dob));
        when(applications.lockOrCreate(HELPER)).thenReturn(app);
        assertThatThrownBy(()->service.submit(authentication,3)).isInstanceOfSatisfying(KycException.class,e->{
            assertThat(e.errors()).containsOnlyKeys("date_of_birth");
            assertThat(e.errors().get("date_of_birth")).isEqualTo("Helper must be at least 18 years old");
        });
        verifyNoSubmissionSideEffects();
        assertThat(app.dateOfBirth()).isEqualTo(LocalDate.parse(dob));
    }

    @Test void enabledRolloutRequiresProfilePhotoForNewApplicationPolicy(){
        profilePhotoProperties.setRequireForNewApplications(true);
        var app=application(Map.of(),KycApplicationStatus.DRAFT,true);
        when(applications.lockOrCreate(HELPER)).thenReturn(app);
        when(documents.current(HELPER)).thenReturn(coreDocuments());

        assertThatThrownBy(()->service.submit(authentication,3))
            .isInstanceOfSatisfying(KycException.class,e->assertThat(e.errors()).containsKey("documents.PROFILE_PHOTO"));

        verifyNoSubmissionSideEffects();
    }

    @Test void enabledRolloutPreservesAnExistingDraftPolicy(){
        profilePhotoProperties.setRequireForNewApplications(true);
        var app=application(Map.of(),KycApplicationStatus.DRAFT,false);
        when(applications.lockOrCreate(HELPER)).thenReturn(app);
        when(documents.current(HELPER)).thenReturn(coreDocuments());
        when(applications.find(HELPER)).thenReturn(Optional.of(app));
        var expected=new KycApplicationResponse(HELPER,"synthetic",false,validator.personal(app),KycApplicationStatus.SUBMITTED,
            4,1,null,null,null,null,selected,List.of(),List.of());
        when(responses.response(helper,app)).thenReturn(expected);

        assertThat(service.submit(authentication,3)).isSameAs(expected);

        verify(applications).submit(HELPER);
        verify(applications,never()).requireProfilePhoto(anyLong());
    }

    private List<KycDocument> coreDocuments(){
        return KycDocumentType.bookingRequired().stream().map(type->new KycDocument(type.ordinal()+1L,HELPER,type,
            "synthetic-key-"+type,"synthetic.png","image/png",12,"synthetic-checksum",1,true,
            KycDocumentStatus.PENDING_APPROVAL,null,null,null,null,null,null)).toList();
    }

    private void verifyNoSubmissionSideEffects(){
        verify(applications,never()).submit(anyLong());
        verify(applications,never()).touch(anyLong());
        verify(applications,never()).savePersonal(anyLong(),anyMap());
        verify(applications,never()).find(anyLong());
        verifyNoInteractions(reviews,jdbc,responses);
    }

    private KycApplication application(Map<String,String> overrides){
        return application(overrides,KycApplicationStatus.DRAFT,false);
    }
    private KycApplication application(Map<String,String> overrides,KycApplicationStatus status,boolean profilePhotoRequired){
        return new KycApplication(HELPER,overrides.getOrDefault("full_legal_name","Synthetic Legal Name"),LocalDate.parse(overrides.getOrDefault("date_of_birth","1995-01-01")),
            "Synthetic Street",null,overrides.getOrDefault("city","Synthetic City"),overrides.getOrDefault("state","Synthetic State"),
            "560001",status,profilePhotoRequired,3,status==KycApplicationStatus.DRAFT?0:1,null,null,null,null,null,null,null);
    }
}
